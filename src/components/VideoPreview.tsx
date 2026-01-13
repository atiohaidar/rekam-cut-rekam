import React, { useRef, useEffect, useCallback } from 'react';
import { Play, Pause, Volume2, VolumeX } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Clip } from '@/types/editor';

interface VideoPreviewProps {
  stream: MediaStream | null;
  isRecording: boolean;
  clips: Clip[];
  playheadPosition: number;
  isPlaying: boolean;
  onPlayPause: () => void;
  onTimeUpdate: (time: number) => void;
}

export function VideoPreview({
  stream,
  isRecording,
  clips,
  playheadPosition,
  isPlaying,
  onPlayPause,
  onTimeUpdate,
}: VideoPreviewProps) {
  const liveVideoRef = useRef<HTMLVideoElement>(null);
  const playbackVideoRef = useRef<HTMLVideoElement>(null);
  const [isMuted, setIsMuted] = React.useState(false);
  const [currentClip, setCurrentClip] = React.useState<Clip | null>(null);

  // Show live stream when recording or when there are no clips
  const showLivePreview = isRecording || clips.length === 0;

  // Set up live stream
  useEffect(() => {
    if (liveVideoRef.current && stream) {
      liveVideoRef.current.srcObject = stream;
    }
  }, [stream]);

  // Find which clip to play based on playhead position
  useEffect(() => {
    if (showLivePreview) return;

    const clip = clips.find(
      c => playheadPosition >= c.startTime && playheadPosition < c.startTime + c.duration
    );
    setCurrentClip(clip || null);
  }, [clips, playheadPosition, showLivePreview]);

  // Control playback video
  useEffect(() => {
    const video = playbackVideoRef.current;
    if (!video || !currentClip || showLivePreview) return;

    const clipTime = playheadPosition - currentClip.startTime;
    const offset = currentClip.sourceOffset || 0;
    const targetTime = offset + clipTime;

    const syncTime = () => {
      // Only sync if the difference is significant to avoid infinite loops/jitter
      if (Math.abs(video.currentTime - targetTime) > 0.1) {
        // Wrap in try-catch because seeking can fail if duration isn't known yet
        try {
          video.currentTime = targetTime;
        } catch (e) {
          console.warn('Seeking failed, metadata might not be ready yet');
        }
      }
    };

    if (video.src !== currentClip.url) {
      video.src = currentClip.url;
      // Wait for metadata to avoid ERR_REQUEST_RANGE_NOT_SATISFIABLE
      video.onloadedmetadata = () => {
        syncTime();
        if (isPlaying) video.play().catch(console.error);
      };
    } else {
      syncTime();
      if (isPlaying && video.paused) {
        video.play().catch(console.error);
      } else if (!isPlaying && !video.paused) {
        video.pause();
      }
    }
  }, [currentClip, isPlaying, playheadPosition, showLivePreview]);

  const handleTimeUpdate = useCallback(() => {
    const video = playbackVideoRef.current;
    if (!video || !currentClip || isRecording || isPlaying === false) return;

    // The playhead position should be:
    // (Current Video Time - Absolute Start in Source) + Clip's Start Time on Timeline
    const offset = currentClip.sourceOffset || 0;
    const clipProgress = video.currentTime - offset;
    const newPosition = currentClip.startTime + clipProgress;

    // Only update if the change is significant to prevent jitter
    if (Math.abs(newPosition - playheadPosition) > 0.01) {
      onTimeUpdate(newPosition);
    }
  }, [currentClip, onTimeUpdate, isRecording, isPlaying, playheadPosition]);

  const formatTime = (seconds: number): string => {
    const mins = Math.floor(seconds / 60);
    const secs = Math.floor(seconds % 60);
    return `${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}`;
  };

  const totalDuration = clips.reduce((max, clip) =>
    Math.max(max, clip.startTime + clip.duration), 0
  );

  return (
    <div className="video-preview flex flex-col w-full h-full max-w-screen-xl mx-auto py-2">
      <div className="relative flex-1 bg-black rounded-xl overflow-hidden shadow-2xl border border-white/10 group">
        {/* Live preview video */}
        <video
          ref={liveVideoRef}
          autoPlay
          muted
          playsInline
          className={`absolute inset-0 w-full h-full object-contain ${showLivePreview ? 'block' : 'hidden'}`}
        />

        {/* Playback video */}
        <video
          ref={playbackVideoRef}
          muted={isMuted}
          playsInline
          onTimeUpdate={handleTimeUpdate}
          className={`absolute inset-0 w-full h-full object-contain ${!showLivePreview && currentClip ? 'block' : 'hidden'}`}
        />

        {/* No content placeholder */}
        {!showLivePreview && !currentClip && (
          <div className="absolute inset-0 flex items-center justify-center text-muted-foreground">
            <p>Tidak ada klip di posisi ini</p>
          </div>
        )}

        {/* Recording indicator */}
        {isRecording && (
          <div className="absolute top-4 left-4 flex items-center gap-2 px-3 py-1.5 rounded-full bg-recording/90 text-white text-sm font-medium recording-pulse">
            <span className="w-2 h-2 rounded-full bg-white animate-pulse" />
            REC
          </div>
        )}

        {/* Live indicator when previewing */}
        {!isRecording && showLivePreview && stream && (
          <div className="absolute top-4 left-4 px-3 py-1.5 rounded-full bg-secondary/80 text-foreground text-sm font-medium">
            LIVE PREVIEW
          </div>
        )}
      </div>

      {/* Playback controls */}
      {!showLivePreview && clips.length > 0 && (
        <div className="flex items-center justify-between px-4 py-3 bg-card border-t border-border">
          <div className="flex items-center gap-2">
            <Button
              variant="ghost"
              size="icon"
              onClick={onPlayPause}
              className="h-9 w-9"
            >
              {isPlaying ? (
                <Pause className="h-5 w-5" />
              ) : (
                <Play className="h-5 w-5" />
              )}
            </Button>
            <Button
              variant="ghost"
              size="icon"
              onClick={() => setIsMuted(!isMuted)}
              className="h-9 w-9"
            >
              {isMuted ? (
                <VolumeX className="h-5 w-5" />
              ) : (
                <Volume2 className="h-5 w-5" />
              )}
            </Button>
          </div>

          <div className="text-sm font-mono text-muted-foreground">
            {formatTime(playheadPosition)} / {formatTime(totalDuration)}
          </div>
        </div>
      )}
    </div>
  );
}
