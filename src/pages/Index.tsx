import React, { useState, useCallback, useEffect } from 'react';
import { Video } from 'lucide-react';
import { DeviceSelector } from '@/components/DeviceSelector';
import { VideoPreview } from '@/components/VideoPreview';
import { RecordingControls } from '@/components/RecordingControls';
import { Timeline } from '@/components/Timeline';
import { Toolbar } from '@/components/Toolbar';
import { useMediaDevices } from '@/hooks/useMediaDevices';
import { useRecorder } from '@/hooks/useRecorder';
import { useEditorHistory } from '@/hooks/useEditorHistory';
import { useFFmpeg } from '@/hooks/useFFmpeg';
import { useToast } from '@/hooks/use-toast';
import { useClipStorage } from '@/hooks/useClipStorage';
import { usePlayback } from '@/hooks/usePlayback';
import { useClipEditor } from '@/hooks/useClipEditor';
import { useVideoExport } from '@/hooks/useVideoExport';
import { useRecordingManager } from '@/hooks/useRecordingManager';
import { Selection } from '@/types/editor';

const Index = () => {
  const { toast } = useToast();

  // Media devices
  const {
    devices,
    stream,
    error: deviceError,
    selectVideoDevice,
    selectAudioDevice,
    getStream,
    stopStream,
    refreshDevices,
  } = useMediaDevices();

  // Recording
  const {
    isRecording,
    recordingDuration,
    formattedDuration,
    startRecording,
    stopRecording,
  } = useRecorder();

  // FFmpeg
  const {
    load: loadFFmpeg,
    isLoaded: isFFmpegLoaded,
    isLoading: isFFmpegLoading,
    loadError: ffmpegLoadError,
    splitVideoAtTime,
    concatenateVideos,
  } = useFFmpeg();

  // Clip storage
  const { clips, setClips, isLoaded } = useClipStorage();

  // Editor state
  const [selectedClipIds, setSelectedClipIds] = useState<string[]>([]);
  const [selection, setSelection] = useState<Selection | null>(null);
  const [zoom, setZoom] = useState(50);

  // History
  const { canUndo, canRedo, pushState, undo, redo, reset } = useEditorHistory(clips);

  // Playback
  const {
    playheadPosition,
    setPlayheadPosition,
    isPlaying,
    setIsPlaying,
    handlePlayPause
  } = usePlayback({ clips });

  // Recording manager
  const {
    recordingClipId,
    setRecordingClipId,
    handleStartRecording,
    handleStopRecording,
  } = useRecordingManager({
    clips,
    setClips,
    pushState,
    currentStream: stream,
    startRecording,
    stopRecording,
    setIsPlaying,
    isRecording,
    recordingDuration,
  });

  // Clip editor
  const {
    handleClipSelect,
    handleClipMove,
    handleClipMoveEnd,
    handleDelete,
    handleDeleteAll,
    handleCut,
  } = useClipEditor({
    clips,
    setClips,
    selectedClipIds,
    setSelectedClipIds,
    selection,
    setSelection,
    playheadPosition,
    pushState,
    isFFmpegLoaded,
    isFFmpegLoading,
    splitVideoAtTime,
  });

  // Video export
  const { isExporting, handleExport } = useVideoExport({
    clips,
    isFFmpegLoaded,
    isFFmpegLoading,
    concatenateVideos,
  });

  // Load FFmpeg on mount
  useEffect(() => {
    loadFFmpeg();
  }, [loadFFmpeg]);

  // Show FFmpeg load error
  useEffect(() => {
    if (ffmpegLoadError) {
      toast({
        title: 'FFmpeg Error',
        description: `Gagal memuat FFmpeg: ${ffmpegLoadError}. Beberapa fitur mungkin tidak tersedia.`,
        variant: 'destructive',
      });
    }
  }, [ffmpegLoadError, toast]);

  // Show device errors
  useEffect(() => {
    if (deviceError) {
      toast({
        title: 'Error Perangkat',
        description: deviceError,
        variant: 'destructive',
      });
    }
  }, [deviceError, toast]);

  // Get stream when devices change
  useEffect(() => {
    if (devices.selectedVideoDeviceId && devices.selectedAudioDeviceId && !isRecording) {
      getStream();
    }
  }, [devices.selectedVideoDeviceId, devices.selectedAudioDeviceId, isRecording, getStream]);

  // Keyboard shortcuts
  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) {
        return;
      }

      const canRecord = !!devices.selectedVideoDeviceId && !!devices.selectedAudioDeviceId;

      if (e.key === 'r' || e.key === 'R') {
        e.preventDefault();
        if (isRecording) {
          handleStopRecording();
        } else if (canRecord) {
          handleStartRecording();
        }
        return;
      }

      if (e.key === ' ') {
        e.preventDefault();
        if (isRecording) {
          handleStopRecording();
        } else {
          handlePlayPause();
        }
        return;
      }

      if (e.key === 'Delete' || e.key === 'Backspace') {
        if (selectedClipIds.length > 0 || selection) {
          handleDelete();
        }
      }

      if ((e.ctrlKey || e.metaKey) && e.key === 'z') {
        e.preventDefault();
        handleUndo();
      }

      if ((e.ctrlKey || e.metaKey) && e.key === 'y') {
        e.preventDefault();
        handleRedo();
      }
    };

    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [
    devices.selectedVideoDeviceId,
    devices.selectedAudioDeviceId,
    selectedClipIds,
    selection,
    isPlaying,
    isRecording,
    handleStartRecording,
    handleStopRecording,
    handlePlayPause,
    handleDelete,
  ]);

  const handleUndo = useCallback(() => {
    const prevClips = undo();
    if (prevClips) {
      setClips(prevClips);
      setSelectedClipIds([]);
      setSelection(null);
    }
  }, [undo, setClips]);

  const handleRedo = useCallback(() => {
    const nextClips = redo();
    if (nextClips) {
      setClips(nextClips);
      setSelectedClipIds([]);
      setSelection(null);
    }
  }, [redo, setClips]);

  const handleDeleteAllWithClear = useCallback(async () => {
    handleDeleteAll();
    setPlayheadPosition(0);
    setIsPlaying(false);
    reset([]);
  }, [handleDeleteAll, setPlayheadPosition, setIsPlaying, reset]);

  const canRecord = !!devices.selectedVideoDeviceId && !!devices.selectedAudioDeviceId;

  return (
    <div className="min-h-screen bg-background flex flex-col">
      {/* Header */}
      <header className="h-14 border-b border-border px-4 flex items-center justify-between bg-card">
        <div className="flex items-center gap-3">
          <div className="w-9 h-9 rounded-lg bg-primary/10 flex items-center justify-center">
            <Video className="h-5 w-5 text-primary" />
          </div>
          <h1 className="text-lg font-semibold text-foreground">Video Recorder</h1>
          {isFFmpegLoading && (
            <span className="text-xs text-muted-foreground animate-pulse">Loading FFmpeg...</span>
          )}
          {isFFmpegLoaded && (
            <span className="text-xs text-green-600">✓ FFmpeg Ready</span>
          )}
        </div>
        <div className="text-xs text-muted-foreground">
          <kbd className="px-1.5 py-0.5 rounded bg-secondary text-secondary-foreground">R</kbd> Rekam
          <span className="mx-2">•</span>
          <kbd className="px-1.5 py-0.5 rounded bg-secondary text-secondary-foreground">Space</kbd> Play/Pause
        </div>
      </header>

      {/* Main content */}
      <div className="flex-1 flex overflow-hidden">
        {/* Left panel - Device selector */}
        <aside className="w-72 border-r border-border p-4 bg-card/50 overflow-y-auto">
          <DeviceSelector
            devices={devices}
            onVideoDeviceChange={selectVideoDevice}
            onAudioDeviceChange={selectAudioDevice}
            onRefresh={refreshDevices}
            disabled={isRecording}
          />

          <div className="mt-6">
            <RecordingControls
              isRecording={isRecording}
              formattedDuration={formattedDuration}
              canRecord={canRecord}
              onStartRecording={handleStartRecording}
              onStopRecording={handleStopRecording}
            />
          </div>
        </aside>

        {/* Main area */}
        <main className="flex-1 flex flex-col overflow-hidden">
          {/* Video preview */}
          <div className="flex-1 p-4 min-h-0">
            <VideoPreview
              stream={stream}
              isRecording={isRecording}
              clips={clips}
              playheadPosition={playheadPosition}
              isPlaying={isPlaying}
              onPlayPause={handlePlayPause}
              onTimeUpdate={setPlayheadPosition}
            />
          </div>

          {/* Bottom panel - Timeline */}
          <div className="border-t border-border bg-card/50">
            <div className="p-3">
              <Toolbar
                canUndo={canUndo}
                canRedo={canRedo}
                canDelete={selectedClipIds.length > 0 || (selection !== null && selection.endTime > selection.startTime)}
                canExport={clips.length > 0}
                canDeleteAll={clips.length > 0}
                isExporting={isExporting}
                zoom={zoom}
                onUndo={handleUndo}
                onRedo={handleRedo}
                onDelete={handleDelete}
                onDeleteAll={handleDeleteAllWithClear}
                onCut={handleCut}
                onExport={handleExport}
                onZoomIn={() => setZoom(prev => Math.min(200, prev + 20))}
                onZoomOut={() => setZoom(prev => Math.max(10, prev - 20))}
              />
            </div>

            <Timeline
              clips={clips}
              selectedClipIds={selectedClipIds}
              selection={selection}
              playheadPosition={playheadPosition}
              zoom={zoom}
              recordingClipId={recordingClipId}
              onClipSelect={handleClipSelect}
              onClipMove={handleClipMove}
              onClipMoveEnd={handleClipMoveEnd}
              onSelectionChange={setSelection}
              onPlayheadChange={setPlayheadPosition}
            />
          </div>
        </main>
      </div>
    </div>
  );
};

export default Index;
