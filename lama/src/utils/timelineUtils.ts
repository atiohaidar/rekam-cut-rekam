import { Clip } from '@/types/editor';

/**
 * Finds a non-overlapping position for a clip
 * @param clip The clip being moved
 * @param newStartTime The desired new start time
 * @param allClips All clips in the timeline
 * @param dragDirection 'left' | 'right' - which direction the clip is being dragged
 * @returns The adjusted start time that doesn't overlap
 */
export function findNonOverlappingPosition(
  clip: Clip,
  newStartTime: number,
  allClips: Clip[],
  dragDirection: 'left' | 'right'
): number {
  const clipDuration = clip.duration;
  const otherClips = allClips.filter(c => c.id !== clip.id).sort((a, b) => a.startTime - b.startTime);

  if (otherClips.length === 0) {
    return Math.max(0, newStartTime);
  }

  const newEndTime = newStartTime + clipDuration;

  // Check for overlaps
  for (const other of otherClips) {
    const otherEnd = other.startTime + other.duration;

    // Check if there's an overlap
    const hasOverlap = newStartTime < otherEnd && newEndTime > other.startTime;

    if (hasOverlap) {
      if (dragDirection === 'left') {
        // Place to the left of the overlapping clip
        const newPos = other.startTime - clipDuration;
        // Recursively check if this new position also overlaps
        return findNonOverlappingPosition(
          { ...clip, startTime: newPos },
          newPos,
          otherClips.map(c => c.id === other.id ? c : c),
          dragDirection
        );
      } else {
        // Place to the right of the overlapping clip
        const newPos = otherEnd;
        // Recursively check if this new position also overlaps
        return findNonOverlappingPosition(
          { ...clip, startTime: newPos },
          newPos,
          otherClips.map(c => c.id === other.id ? c : c),
          dragDirection
        );
      }
    }
  }

  return Math.max(0, newStartTime);
}

/**
 * Determines drag direction based on original and new position
 */
export function getDragDirection(originalStart: number, newStart: number): 'left' | 'right' {
  return newStart < originalStart ? 'left' : 'right';
}

/**
 * Finds the nearest snap position for a clip being dragged
 * @param currentX The current pixel position of the clip start
 * @param zoom Zoom level (pixels per second)
 * @param clips All clips in the timeline
 * @param draggedClipId ID of the clip being dragged
 * @param playheadPosition Current playhead position in seconds
 * @param thresholdSnapPixels Distance in pixels to trigger snapping (default: 10)
 * @returns The new time position (seconds) and whether a snap occurred
 */
export function getSnapPosition(
  currentX: number,
  zoom: number,
  clips: Clip[],
  draggedClipId: string | null,
  playheadPosition: number,
  thresholdSnapPixels: number = 15
): { time: number; snapped: boolean; snapLineX?: number } {
  const snapThresholdTime = thresholdSnapPixels / zoom;
  const currentTime = currentX / zoom;

  const snapPoints: number[] = [0, playheadPosition]; // Start of timeline and playhead

  // Add start and end points of other clips
  clips.forEach(clip => {
    if (clip.id === draggedClipId) return;
    snapPoints.push(clip.startTime);
    snapPoints.push(clip.startTime + clip.duration);
  });

  // Find nearest snap point
  let nearestSnapPoint = -1;
  let minDistance = Infinity;

  // Check for snapping the START of the dragged clip
  for (const point of snapPoints) {
    const distance = Math.abs(currentTime - point);
    if (distance < minDistance) {
      minDistance = distance;
      nearestSnapPoint = point;
    }
  }

  // Check for snapping the END of the dragged clip
  if (draggedClipId) {
    const draggedClip = clips.find(c => c.id === draggedClipId);
    if (draggedClip) {
      const duration = draggedClip.duration;
      const currentEndTime = currentTime + duration;

      for (const point of snapPoints) {
        const distance = Math.abs(currentEndTime - point);
        // We prioritize snapping start, but if end is closer, we snap end
        if (distance < minDistance) {
          minDistance = distance;
          nearestSnapPoint = point - duration; // Adjust back to start time
        }
      }
    }
  }

  if (minDistance <= snapThresholdTime) {
    return {
      time: nearestSnapPoint,
      snapped: true,
      snapLineX: nearestSnapPoint * zoom
    };
  }

  return { time: currentTime, snapped: false };
}
