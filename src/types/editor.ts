export interface Clip {
  id: string;
  blob: Blob;
  url: string;
  startTime: number; // Position in timeline (seconds)
  duration: number; // Playback duration
  sourceOffset?: number; // Start offset within the source blob (seconds)
  thumbnails?: string[];
}

export interface Selection {
  startTime: number;
  endTime: number;
}

export interface EditorState {
  clips: Clip[];
  selectedClipIds: string[];
  selection: Selection | null;
  playheadPosition: number;
  isPlaying: boolean;
  zoom: number; // pixels per second
}

export interface HistoryState {
  clips: Clip[];
}

export interface MediaDevices {
  videoDevices: MediaDeviceInfo[];
  audioDevices: MediaDeviceInfo[];
  selectedVideoDeviceId: string | null;
  selectedAudioDeviceId: string | null;
}
