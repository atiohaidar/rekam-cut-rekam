import { Clip } from '@/types/editor';

export async function exportToMP4(clips: Clip[]): Promise<Blob> {
  // Sort clips by start time
  const sortedClips = [...clips].sort((a, b) => a.startTime - b.startTime);
  
  if (sortedClips.length === 0) {
    throw new Error('Tidak ada klip untuk diekspor');
  }

  // For a simple implementation without a complex video processing library,
  // we'll concatenate the blobs. Note: This is a simplified approach.
  // For production, you'd want to use something like FFmpeg.wasm
  
  // If there's only one clip, just return it
  if (sortedClips.length === 1) {
    return sortedClips[0].blob;
  }

  // Create a combined blob from all clips
  // This is a simplified approach - real video editing would require proper processing
  const allBlobs = sortedClips.map(clip => clip.blob);
  
  // For WebM, we can try to concatenate by reading and combining
  // Note: This won't work perfectly for all cases
  const combinedBlob = new Blob(allBlobs, { type: 'video/webm' });
  
  return combinedBlob;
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
