import React, { useRef, useState, useCallback, useEffect } from 'react';
import { Clip, Selection } from '@/types/editor';
import { findNonOverlappingPosition, getDragDirection, getSnapPosition } from '@/utils/timelineUtils';
import { Waveform } from '@/components/Waveform';

interface TimelineProps {
  clips: Clip[];
  selectedClipIds: string[];
  selection: Selection | null;
  playheadPosition: number;
  zoom: number;
  recordingClipId?: string | null;
  onClipSelect: (clipId: string, multi?: boolean) => void;
  onClipMove: (clipId: string, newStartTime: number) => void;
  onClipMoveEnd: (clipId: string, originalStartTime: number) => void;
  onSelectionChange: (selection: Selection | null) => void;
  onPlayheadChange: (position: number) => void;
}

export function Timeline({
  clips,
  selectedClipIds,
  selection,
  playheadPosition,
  zoom,
  recordingClipId,
  onClipSelect,
  onClipMove,
  onClipMoveEnd,
  onSelectionChange,
  onPlayheadChange,
}: TimelineProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [isDraggingClip, setIsDraggingClip] = useState(false);
  const [isDraggingSelection, setIsDraggingSelection] = useState(false);
  const [dragStartX, setDragStartX] = useState(0);
  const [dragClipId, setDragClipId] = useState<string | null>(null);
  const [dragClipOriginalStart, setDragClipOriginalStart] = useState(0);
  const [snapLineX, setSnapLineX] = useState<number | null>(null);

  // Refs for data accessed in event listeners to avoid re-binding
  const clipsRef = useRef(clips);
  const playheadRef = useRef(playheadPosition);
  const zoomRef = useRef(zoom);

  useEffect(() => {
    clipsRef.current = clips;
  }, [clips]);

  useEffect(() => {
    playheadRef.current = playheadPosition;
  }, [playheadPosition]);

  useEffect(() => {
    zoomRef.current = zoom;
  }, [zoom]);

  const totalDuration = Math.max(
    30, // Minimum 30 seconds visible
    ...clips.map(c => c.startTime + c.duration + 5)
  );

  const timeToPixel = (time: number) => time * zoom;
  const pixelToTime = useCallback((pixel: number) => pixel / zoom, [zoom]);

  // Auto-scroll logic
  useEffect(() => {
    const container = containerRef.current;
    if (!container || isDraggingClip || isDraggingSelection) return;

    // Only auto-scroll if we are playing (playhead moving)
    // We can infer playing if playheadPosition matches a recent update, 
    // but here we just check if playhead is near the edge.
    // simpler: If playhead is out of view, scroll to it.

    // Check if playhead is visible
    const playheadX = playheadPosition * zoom;
    const scrollLeft = container.scrollLeft;
    const clientWidth = container.clientWidth;

    // Padding to keep playhead not exactly at the edge
    const padding = clientWidth * 0.2;

    if (playheadX > scrollLeft + clientWidth - padding) {
      // Scroll forward
      container.scrollTo({ left: playheadX - padding, behavior: 'smooth' });
    } else if (playheadX < scrollLeft) {
      // Scroll backward (jump back)
      container.scrollTo({ left: playheadX - padding, behavior: 'smooth' });
    }
  }, [playheadPosition, zoom, isDraggingClip, isDraggingSelection]);


  const handleTimelineClick = useCallback((e: React.MouseEvent) => {
    if (isDraggingClip || isDraggingSelection) return;

    const rect = containerRef.current?.getBoundingClientRect();
    if (!rect) return;

    const x = e.clientX - rect.left + (containerRef.current?.scrollLeft || 0);
    const time = Math.max(0, x / zoom);
    onPlayheadChange(time);
    onSelectionChange(null);
  }, [isDraggingClip, isDraggingSelection, zoom, onPlayheadChange, onSelectionChange]);

  const handleClipMouseDown = useCallback((e: React.MouseEvent, clip: Clip) => {
    e.stopPropagation();

    const rect = containerRef.current?.getBoundingClientRect();
    if (!rect) return;

    setIsDraggingClip(true);
    setDragClipId(clip.id);
    setDragStartX(e.clientX);
    setDragClipOriginalStart(clip.startTime);
    onClipSelect(clip.id, e.ctrlKey || e.metaKey);
  }, [onClipSelect]);

  const handleSelectionStart = useCallback((e: React.MouseEvent) => {
    if (e.button !== 0 || e.target !== containerRef.current) return;

    const rect = containerRef.current?.getBoundingClientRect();
    if (!rect) return;

    const x = e.clientX - rect.left + (containerRef.current?.scrollLeft || 0);
    const time = Math.max(0, x / zoom);

    setIsDraggingSelection(true);
    setDragStartX(x);
    onSelectionChange({ startTime: time, endTime: time });
  }, [zoom, onSelectionChange]);

  useEffect(() => {
    const handleMouseMove = (e: MouseEvent) => {
      // Access refs for latest values
      const currentZoom = zoomRef.current;
      const currentClips = clipsRef.current;
      const currentPlayhead = playheadRef.current;

      if (isDraggingClip && dragClipId) {
        const deltaX = e.clientX - dragStartX;
        const deltaTime = deltaX / currentZoom;
        let newStartTime = Math.max(0, dragClipOriginalStart + deltaTime);

        // Apply Snapping
        const containerRect = containerRef.current?.getBoundingClientRect();
        if (containerRect) {
          // Calculate the visual X position of the dragged clip
          const currentClipX = newStartTime * currentZoom;

          const snapResult = getSnapPosition(
            currentClipX,
            currentZoom,
            currentClips,
            dragClipId,
            currentPlayhead
          );

          if (snapResult.snapped) {
            newStartTime = snapResult.time;
            setSnapLineX(snapResult.snapLineX || null);
          } else {
            setSnapLineX(null);
          }
        }

        onClipMove(dragClipId, newStartTime);
      }

      if (isDraggingSelection && containerRef.current) {
        const rect = containerRef.current.getBoundingClientRect();
        const x = e.clientX - rect.left + containerRef.current.scrollLeft;
        const startX = Math.min(dragStartX, x);
        const endX = Math.max(dragStartX, x);

        const startTime = Math.max(0, startX / currentZoom);
        const endTime = endX / currentZoom;

        onSelectionChange({ startTime, endTime });
      }
    };

    const handleMouseUp = () => {
      if (isDraggingClip && dragClipId) {
        onClipMoveEnd(dragClipId, dragClipOriginalStart);
      }
      setIsDraggingClip(false);
      setIsDraggingSelection(false);
      setDragClipId(null);
      setSnapLineX(null); // Clear snap line
    };

    if (isDraggingClip || isDraggingSelection) {
      window.addEventListener('mousemove', handleMouseMove);
      window.addEventListener('mouseup', handleMouseUp);
    }

    return () => {
      window.removeEventListener('mousemove', handleMouseMove);
      window.removeEventListener('mouseup', handleMouseUp);
    };
  }, [isDraggingClip, isDraggingSelection, dragClipId, dragStartX, dragClipOriginalStart, onClipMove, onClipMoveEnd, onSelectionChange]); // Removed changing deps

  const renderTimeRuler = () => {
    const marks = [];
    const interval = zoom >= 50 ? 1 : zoom >= 25 ? 5 : 10;

    for (let t = 0; t <= totalDuration; t += interval) {
      const x = timeToPixel(t);
      marks.push(
        <div key={t} className="absolute top-0 bottom-0" style={{ left: x }}>
          <div className="h-3 w-px bg-muted-foreground/30" />
          <span className="absolute top-3 -translate-x-1/2 text-[10px] text-muted-foreground">
            {formatTime(t)}
          </span>
        </div>
      );
    }
    return marks;
  };

  const formatTime = (seconds: number): string => {
    const mins = Math.floor(seconds / 60);
    const secs = Math.floor(seconds % 60);
    return `${mins}:${secs.toString().padStart(2, '0')}`;
  };

  return (
    <div className="panel flex flex-col">
      <div className="panel-header">Timeline</div>

      <div
        ref={containerRef}
        className="relative flex-1 overflow-x-auto overflow-y-hidden bg-timeline-bg cursor-crosshair"
        onClick={handleTimelineClick}
        onMouseDown={handleSelectionStart}
        style={{ minHeight: 120 }}
      >
        {/* Time ruler */}
        <div
          className="h-8 border-b border-border relative"
          style={{ width: timeToPixel(totalDuration) }}
        >
          {renderTimeRuler()}
        </div>

        {/* Track area */}
        <div
          className="relative h-20 bg-timeline-track/50"
          style={{ width: timeToPixel(totalDuration) }}
        >
          {/* Snap Line Guide */}
          {snapLineX !== null && (
            <div
              className="absolute top-0 bottom-0 w-px bg-yellow-400 z-50 pointer-events-none"
              style={{ left: snapLineX }}
            />
          )}

          {/* Clips */}
          {clips.map(clip => {
            const isRecording = recordingClipId === clip.id;
            return (
              <div
                key={clip.id}
                className={`timeline-clip absolute top-2 bottom-2 ${selectedClipIds.includes(clip.id) ? 'selected' : ''
                  } ${isRecording ? 'animate-pulse ring-2 ring-red-500' : ''
                  }`}
                style={{
                  left: timeToPixel(clip.startTime),
                  width: timeToPixel(clip.duration),
                }}
                onMouseDown={(e) => handleClipMouseDown(e, clip)}
              >
                <div className="px-2 py-1 text-xs text-white truncate flex items-center gap-1">
                  {isRecording && (
                    <span className="w-2 h-2 bg-red-500 rounded-full animate-pulse" />
                  )}
                  {formatTime(clip.duration)}
                </div>

                {/* Optimized Waveform */}
                <Waveform duration={clip.duration} clipId={clip.id} />
              </div>
            );
          })}

          {/* Selection overlay */}
          {selection && selection.endTime > selection.startTime && (
            <div
              className="selection-overlay"
              style={{
                left: timeToPixel(selection.startTime),
                width: timeToPixel(selection.endTime - selection.startTime),
              }}
            />
          )}

          {/* Playhead */}
          <div
            className="playhead"
            style={{ left: timeToPixel(playheadPosition) }}
          />
        </div>

        {/* Empty state */}
        {clips.length === 0 && (
          <div className="absolute inset-0 flex items-center justify-center pointer-events-none">
            <p className="text-muted-foreground text-sm">
              Tekan R untuk mulai merekam
            </p>
          </div>
        )}
      </div>
    </div>
  );
}
