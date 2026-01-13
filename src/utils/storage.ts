import { Clip } from '@/types/editor';

const STORAGE_KEY = 'video-editor-clips';

interface StoredClip {
  id: string;
  startTime: number;
  duration: number;
  blobBase64: string;
}

export async function saveClipsToStorage(clips: Clip[]): Promise<void> {
  try {
    const storedClips: StoredClip[] = await Promise.all(
      clips.map(async (clip) => {
        const blobBase64 = await blobToBase64(clip.blob);
        return {
          id: clip.id,
          startTime: clip.startTime,
          duration: clip.duration,
          blobBase64,
        };
      })
    );
    localStorage.setItem(STORAGE_KEY, JSON.stringify(storedClips));
  } catch (error) {
    console.error('Failed to save clips to storage:', error);
  }
}

export async function loadClipsFromStorage(): Promise<Clip[]> {
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    if (!stored) return [];

    const storedClips: StoredClip[] = JSON.parse(stored);
    const clips: Clip[] = storedClips.map((stored) => {
      const blob = base64ToBlob(stored.blobBase64, 'video/webm');
      const url = URL.createObjectURL(blob);
      return {
        id: stored.id,
        startTime: stored.startTime,
        duration: stored.duration,
        blob,
        url,
      };
    });
    return clips;
  } catch (error) {
    console.error('Failed to load clips from storage:', error);
    return [];
  }
}

export function clearClipsFromStorage(): void {
  localStorage.removeItem(STORAGE_KEY);
}

function blobToBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onloadend = () => {
      const base64 = reader.result as string;
      resolve(base64);
    };
    reader.onerror = reject;
    reader.readAsDataURL(blob);
  });
}

function base64ToBlob(base64: string, type: string): Blob {
  const parts = base64.split(',');
  const byteString = atob(parts[1]);
  const ab = new ArrayBuffer(byteString.length);
  const ia = new Uint8Array(ab);
  for (let i = 0; i < byteString.length; i++) {
    ia[i] = byteString.charCodeAt(i);
  }
  return new Blob([ab], { type });
}
