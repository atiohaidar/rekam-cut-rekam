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
