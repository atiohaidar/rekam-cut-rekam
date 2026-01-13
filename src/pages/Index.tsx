import { useState, useRef, useEffect, useCallback } from 'react';
import { useClipStorage } from '@/hooks/useClipStorage';
import { useClipEditor } from '@/hooks/useClipEditor';
import { useRecorder } from '@/hooks/useRecorder';
import { useFFmpeg } from '@/hooks/useFFmpeg';
import { useVideoExport } from '@/hooks/useVideoExport';
import { useMediaDevices } from '@/hooks/useMediaDevices';
import { useRecordingManager } from '@/hooks/useRecordingManager';
import { VideoPreview } from '@/components/VideoPreview';
import { Toolbar } from '@/components/Toolbar';
import { DeviceSelector } from '@/components/DeviceSelector';
import { RecordingControls } from '@/components/RecordingControls';
import { AdvancedTimeline } from '@/components/AdvancedTimeline';
import { Header } from '@/components/Header';
import { Clip } from '@/types/editor';
import { toast } from 'sonner';

const Index = () => {
  const [zoom, setZoom] = useState(50);
  const [playheadPosition, setPlayheadPosition] = useState(0);
  const [isPlaying, setIsPlaying] = useState(false);

  const { clips, setClips, addClip, updateClip, deleteClip, deleteAllClips } = useClipStorage();

  const { isLoaded: isFFmpegLoaded, isLoading: isFFmpegLoading, loadError: ffmpegError, concatenateVideos, splitVideoAtTime, load: loadFFmpeg } = useFFmpeg();
  const {
    selectedClipIds,
    selection,
    handleClipSelect,
    setSelection,
    handleClipMove,
    handleClipMoveEnd,
    handleDelete,
    handleDeleteAll,
    handleCut,
    handleCompact,
    canUndo,
    canRedo,
    handleUndo,
    handleRedo,
    pushState,
  } = useClipEditor({
    clips,
    setClips,
    playheadPosition,
    splitVideoAtTime,
    isFFmpegLoaded
  });

  const { isExporting, handleExport } = useVideoExport({
    clips,
    isFFmpegLoaded,
    isFFmpegLoading,
    concatenateVideos,
    loadFFmpeg,
  });

  // Media devices
  const {
    devices,
    stream,
    error: deviceError,
    selectVideoDevice,
    selectAudioDevice,
    getStream,
    refreshDevices,
    stopStream,
  } = useMediaDevices();

  const {
    isRecording,
    recordingDuration: recordingTime,
    startRecording,
    stopRecording,
  } = useRecorder();

  // Recording manager
  const {
    recordingClipId,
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
    recordingDuration: recordingTime,
  });

  // Get stream when devices change
  useEffect(() => {
    if (devices.selectedVideoDeviceId && devices.selectedAudioDeviceId && !isRecording) {
      getStream();
    }
  }, [devices.selectedVideoDeviceId, devices.selectedAudioDeviceId, isRecording, getStream]);

  // Error handling
  useEffect(() => {
    if (deviceError) {
      toast.error(deviceError);
    }
  }, [deviceError]);

  const handlePlayPause = () => {
    setIsPlaying(!isPlaying);
  };

  const isClipUnderPlayhead = clips.some(c =>
    playheadPosition >= c.startTime && playheadPosition < (c.startTime + c.duration)
  );
  const canCut = (selectedClipIds.length > 0 || isClipUnderPlayhead) && clips.length > 0;

  // Auto-load FFmpeg on mount
  useEffect(() => {
    loadFFmpeg();
  }, [loadFFmpeg]);

  // Keyboard shortcuts
  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      // Ignore if user is typing in an input
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) {
        return;
      }

      switch (e.code) {
        case 'Space':
          e.preventDefault();
          handlePlayPause();
          break;
        case 'KeyR':
          if (!isRecording) {
            handleStartRecording();
          } else {
            handleStopRecording();
          }
          break;
        case 'KeyC':
          if (canCut) handleCut();
          break;
        case 'Delete':
        case 'Backspace':
          if (selectedClipIds.length > 0) handleDelete();
          break;
        case 'KeyZ':
          if (e.ctrlKey || e.metaKey) {
            if (e.shiftKey) {
              if (canRedo) handleRedo();
            } else {
              if (canUndo) handleUndo();
            }
          }
          break;
      }
    };

    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [
    isRecording,
    handleStartRecording,
    handleStopRecording,
    handlePlayPause,
    canCut,
    handleCut,
    selectedClipIds,
    handleDelete,
    canUndo,
    canRedo,
    handleUndo,
    handleRedo
  ]);

  const handleDeleteAllWithClear = () => {
    handleDeleteAll();
    setPlayheadPosition(0);
  };

  return (
    <div className="flex flex-col h-screen bg-background overflow-hidden font-sans">
      <Header isFFmpegLoaded={isFFmpegLoaded} isFFmpegLoading={isFFmpegLoading} loadError={ffmpegError} />

      <div className="flex-1 flex overflow-hidden">
        {/* Sidebar for Controls */}
        <aside className="w-80 border-r border-border p-4 bg-card/30 overflow-y-auto flex flex-col gap-6">
          <DeviceSelector
            devices={devices}
            onVideoDeviceChange={selectVideoDevice}
            onAudioDeviceChange={selectAudioDevice}
            onRefresh={refreshDevices}
            disabled={isRecording}
          />
          <RecordingControls
            isRecording={isRecording}
            formattedDuration={`${Math.floor(recordingTime / 60).toString().padStart(2, '0')}:${(recordingTime % 60).toString().padStart(2, '0')}`}
            canRecord={!!stream}
            onStartRecording={handleStartRecording}
            onStopRecording={handleStopRecording}
          />
        </aside>

        <main className="flex-1 flex flex-col overflow-hidden bg-black/5">
          {/* Top part - Preview (Maximized) */}
          <div className="flex-1 relative overflow-hidden flex flex-col items-center justify-center p-6">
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

          {/* Bottom panel - Toolbar & Timeline */}
          <div className="border-t border-border bg-card/50 backdrop-blur-sm">
            <div className="px-4 py-2">
              <Toolbar
                canUndo={canUndo}
                canRedo={canRedo}
                canDelete={selectedClipIds.length > 0}
                canCut={canCut}
                canExport={clips.length > 0}
                canDeleteAll={clips.length > 0}
                isExporting={isExporting}
                zoom={zoom}
                onUndo={handleUndo}
                onRedo={handleRedo}
                onDelete={handleDelete}
                onDeleteAll={handleDeleteAllWithClear}
                onCut={handleCut}
                onCompact={handleCompact}
                onExport={handleExport}
                onZoomIn={() => setZoom(prev => Math.min(200, prev + 20))}
                onZoomOut={() => setZoom(prev => Math.max(10, prev - 20))}
              />
            </div>

            <div className="h-auto bg-background/50 relative border-t border-border">
              <AdvancedTimeline
                clips={clips}
                selectedClipIds={selectedClipIds}
                playheadPosition={playheadPosition}
                onClipSelect={handleClipSelect}
                onClipMove={handleClipMove}
                onPlayheadChange={setPlayheadPosition}
                onSelectionChange={setSelection}
                zoom={zoom}
              />
            </div>
          </div>
        </main>
      </div>
    </div>
  );
};

export default Index;
