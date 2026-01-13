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
import { useToast } from '@/hooks/use-toast';
import { Clip, Selection } from '@/types/editor';
import { exportToMP4, downloadBlob, generateExportFilename } from '@/utils/videoExport';
import { saveClipsToStorage, loadClipsFromStorage, clearClipsFromStorage } from '@/utils/storage';
import { findNonOverlappingPosition } from '@/utils/timelineUtils';

const Index = () => {
  const { toast } = useToast();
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

  const {
    isRecording,
    formattedDuration,
    startRecording,
    stopRecording,
  } = useRecorder();

  const [clips, setClips] = useState<Clip[]>([]);
  const [selectedClipIds, setSelectedClipIds] = useState<string[]>([]);
  const [selection, setSelection] = useState<Selection | null>(null);
  const [playheadPosition, setPlayheadPosition] = useState(0);
  const [isPlaying, setIsPlaying] = useState(false);
  const [zoom, setZoom] = useState(50);
  const [isExporting, setIsExporting] = useState(false);
  const [isLoaded, setIsLoaded] = useState(false);

  const { canUndo, canRedo, pushState, undo, redo, reset } = useEditorHistory(clips);

  // Load clips from storage on mount
  useEffect(() => {
    const loadSavedClips = async () => {
      const savedClips = await loadClipsFromStorage();
      if (savedClips.length > 0) {
        setClips(savedClips);
        reset(savedClips);
        toast({
          title: 'Proyek Dimuat',
          description: `${savedClips.length} klip berhasil dimuat dari penyimpanan`,
        });
      }
      setIsLoaded(true);
    };
    loadSavedClips();
  }, []);

  // Auto-save clips whenever they change
  useEffect(() => {
    if (isLoaded) {
      saveClipsToStorage(clips);
    }
  }, [clips, isLoaded]);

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
  }, [devices.selectedVideoDeviceId, devices.selectedAudioDeviceId]);

  // Playback logic
  useEffect(() => {
    if (!isPlaying) return;

    const interval = setInterval(() => {
      setPlayheadPosition(prev => {
        const maxTime = clips.reduce((max, clip) => 
          Math.max(max, clip.startTime + clip.duration), 0
        );
        
        if (prev >= maxTime) {
          setIsPlaying(false);
          return 0;
        }
        return prev + 0.1;
      });
    }, 100);

    return () => clearInterval(interval);
  }, [isPlaying, clips]);

  // Keyboard shortcuts
  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      // Ignore if typing in an input
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) {
        return;
      }

      // R key - toggle recording
      if (e.key === 'r' || e.key === 'R') {
        e.preventDefault();
        if (isRecording) {
          handleStopRecording();
        } else if (canRecord) {
          handleStartRecording();
        }
        return;
      }

      // Space key - stop recording or play/pause
      if (e.key === ' ') {
        e.preventDefault();
        if (isRecording) {
          handleStopRecording();
        } else {
          handlePlayPause();
        }
        return;
      }

      // Delete/Backspace - delete selected
      if (e.key === 'Delete' || e.key === 'Backspace') {
        if (selectedClipIds.length > 0 || selection) {
          handleDelete();
        }
      }

      // Ctrl+Z - undo
      if ((e.ctrlKey || e.metaKey) && e.key === 'z') {
        e.preventDefault();
        handleUndo();
      }

      // Ctrl+Y - redo
      if ((e.ctrlKey || e.metaKey) && e.key === 'y') {
        e.preventDefault();
        handleRedo();
      }
    };

    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [selectedClipIds, selection, clips, isPlaying, isRecording]);

  const canRecord = !!devices.selectedVideoDeviceId && !!devices.selectedAudioDeviceId;

  const handleStartRecording = useCallback(async () => {
    const recordingStream = await getStream();
    if (recordingStream) {
      await startRecording(recordingStream);
      setIsPlaying(false); // Stop playback when recording starts
    }
  }, [getStream, startRecording]);

  const handleStopRecording = useCallback(async () => {
    const newClip = await stopRecording();
    if (newClip) {
      // Calculate start time for new clip (after all existing clips, no overlap)
      const lastEnd = clips.reduce((max, clip) => 
        Math.max(max, clip.startTime + clip.duration), 0
      );
      
      newClip.startTime = lastEnd;
      
      const updatedClips = [...clips, newClip];
      setClips(updatedClips);
      pushState(updatedClips);
      
      toast({
        title: 'Rekaman Selesai',
        description: `Klip berdurasi ${Math.round(newClip.duration)} detik ditambahkan ke timeline`,
      });
    }
  }, [clips, stopRecording, pushState, toast]);

  const handleClipSelect = useCallback((clipId: string, multi?: boolean) => {
    setSelectedClipIds(prev => {
      if (multi) {
        return prev.includes(clipId) 
          ? prev.filter(id => id !== clipId)
          : [...prev, clipId];
      }
      return [clipId];
    });
    setSelection(null);
  }, []);

  const handleClipMove = useCallback((clipId: string, newStartTime: number) => {
    setClips(prev => {
      const updated = prev.map(clip =>
        clip.id === clipId ? { ...clip, startTime: newStartTime } : clip
      );
      return updated;
    });
  }, []);

  const handleClipMoveEnd = useCallback((clipId: string, originalStartTime: number) => {
    // Check if position actually changed
    const clip = clips.find(c => c.id === clipId);
    if (clip && clip.startTime !== originalStartTime) {
      pushState(clips);
    }
  }, [clips, pushState]);

  const handleDelete = useCallback(() => {
    if (selectedClipIds.length > 0) {
      const updatedClips = clips.filter(c => !selectedClipIds.includes(c.id));
      setClips(updatedClips);
      setSelectedClipIds([]);
      pushState(updatedClips);
    } else if (selection && selection.endTime > selection.startTime) {
      // Delete parts of clips that overlap with selection
      const updatedClips = clips.flatMap(clip => {
        const clipEnd = clip.startTime + clip.duration;
        
        // Clip is entirely within selection - remove it
        if (clip.startTime >= selection.startTime && clipEnd <= selection.endTime) {
          return [];
        }
        
        // No overlap
        if (clipEnd <= selection.startTime || clip.startTime >= selection.endTime) {
          return [clip];
        }
        
        // Partial overlap - remove clips that have any overlap
        return [];
      });
      
      setClips(updatedClips);
      setSelection(null);
      pushState(updatedClips);
    }
  }, [clips, selectedClipIds, selection, pushState]);

  const handleDeleteAll = useCallback(() => {
    if (clips.length === 0) return;
    
    // Revoke all blob URLs
    clips.forEach(clip => {
      URL.revokeObjectURL(clip.url);
    });
    
    setClips([]);
    setSelectedClipIds([]);
    setSelection(null);
    setPlayheadPosition(0);
    setIsPlaying(false);
    clearClipsFromStorage();
    reset([]);
    
    toast({
      title: 'Semua Dihapus',
      description: 'Semua klip telah dihapus dari timeline',
    });
  }, [clips, reset, toast]);

  const handleCut = useCallback(() => {
    if (selectedClipIds.length !== 1) return;
    
    const clipToCut = clips.find(c => c.id === selectedClipIds[0]);
    if (!clipToCut) return;
    
    const cutTime = playheadPosition;
    const clipEnd = clipToCut.startTime + clipToCut.duration;
    
    // Check if playhead is within the clip
    if (cutTime <= clipToCut.startTime || cutTime >= clipEnd) return;
    
    toast({
      title: 'Fitur Terbatas',
      description: 'Pemotongan video memerlukan pemrosesan lanjutan. Fitur ini dalam pengembangan.',
      variant: 'default',
    });
  }, [clips, selectedClipIds, playheadPosition, toast]);

  const handleUndo = useCallback(() => {
    const prevClips = undo();
    if (prevClips) {
      setClips(prevClips);
      setSelectedClipIds([]);
      setSelection(null);
    }
  }, [undo]);

  const handleRedo = useCallback(() => {
    const nextClips = redo();
    if (nextClips) {
      setClips(nextClips);
      setSelectedClipIds([]);
      setSelection(null);
    }
  }, [redo]);

  const handlePlayPause = useCallback(() => {
    if (clips.length === 0) return;
    setIsPlaying(prev => !prev);
  }, [clips.length]);

  const handleExport = useCallback(async () => {
    if (clips.length === 0) return;
    
    setIsExporting(true);
    try {
      const exportedBlob = await exportToMP4(clips);
      downloadBlob(exportedBlob, generateExportFilename());
      toast({
        title: 'Export Berhasil',
        description: 'Video telah diunduh ke perangkat Anda',
      });
    } catch (error) {
      toast({
        title: 'Export Gagal',
        description: error instanceof Error ? error.message : 'Terjadi kesalahan saat mengekspor',
        variant: 'destructive',
      });
    } finally {
      setIsExporting(false);
    }
  }, [clips, toast]);

  return (
    <div className="min-h-screen bg-background flex flex-col">
      {/* Header */}
      <header className="h-14 border-b border-border px-4 flex items-center justify-between bg-card">
        <div className="flex items-center gap-3">
          <div className="w-9 h-9 rounded-lg bg-primary/10 flex items-center justify-center">
            <Video className="h-5 w-5 text-primary" />
          </div>
          <h1 className="text-lg font-semibold text-foreground">Video Recorder</h1>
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
                onDeleteAll={handleDeleteAll}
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
