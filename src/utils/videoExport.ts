import { Clip } from '@/types/editor';

/**
 * Export clips to a single video file
 * Note: This function is now a simple wrapper. The actual FFmpeg processing
 * should be done at the component level using the useFFmpeg hook.
 * This maintains backward compatibility for simple cases.
 */
export async function exportToMP4(clips: Clip[]): Promise<Blob> {
  // Sort clips by start time
  const sortedClips = [...clips].sort((a, b) => a.startTime - b.startTime);

  if (sortedClips.length === 0) {
    throw new Error('Tidak ada klip untuk diekspor');
  }

  // If there's only one clip, just return it
  if (sortedClips.length === 1) {
    return sortedClips[0].blob;
  }

  // For multiple clips, return a simple concatenation
  // The component should use FFmpeg for proper merging
  const allBlobs = sortedClips.map(clip => clip.blob);
  const combinedBlob = new Blob(allBlobs, { type: 'video/webm' });

  return combinedBlob;
}

/**
 * Get sorted clips as blobs for FFmpeg processing
 */
export function getClipsForExport(clips: Clip[]): Blob[] {
  const sortedClips = [...clips].sort((a, b) => a.startTime - b.startTime);
  return sortedClips.map(clip => clip.blob);
}

export function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
}

export function generateExportFilename(): string {
  const now = new Date();
  const timestamp = now.toISOString().replace(/[:.]/g, '-').slice(0, -5);
  return `recording-${timestamp}.webm`;
}
