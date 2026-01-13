import React, { useRef, useState, useCallback, useEffect } from 'react';
import { Clip, Selection } from '@/types/editor';
import { findNonOverlappingPosition, getDragDirection } from '@/utils/timelineUtils';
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

  const totalDuration = Math.max(
    30, // Minimum 30 seconds visible
    ...clips.map(c => c.startTime + c.duration + 5)
  );

  const timeToPixel = (time: number) => time * zoom;
  const pixelToTime = (pixel: number) => pixel / zoom;

  const handleTimelineClick = useCallback((e: React.MouseEvent) => {
    if (isDraggingClip || isDraggingSelection) return;

    const rect = containerRef.current?.getBoundingClientRect();
    if (!rect) return;

    const x = e.clientX - rect.left + (containerRef.current?.scrollLeft || 0);
    const time = Math.max(0, pixelToTime(x));
    onPlayheadChange(time);
    onSelectionChange(null);
  }, [isDraggingClip, isDraggingSelection, pixelToTime, onPlayheadChange, onSelectionChange]);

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
    const time = Math.max(0, pixelToTime(x));

    setIsDraggingSelection(true);
    setDragStartX(x);
    onSelectionChange({ startTime: time, endTime: time });
  }, [pixelToTime, onSelectionChange]);

  useEffect(() => {
    const handleMouseMove = (e: MouseEvent) => {
      if (isDraggingClip && dragClipId) {
        const deltaX = e.clientX - dragStartX;
        const deltaTime = pixelToTime(deltaX);
        const newStartTime = Math.max(0, dragClipOriginalStart + deltaTime);

        // Find clip and calculate non-overlapping position
        const clip = clips.find(c => c.id === dragClipId);
        if (clip) {
          const direction = getDragDirection(dragClipOriginalStart, newStartTime);
          const adjustedPosition = findNonOverlappingPosition(clip, newStartTime, clips, direction);
          onClipMove(dragClipId, adjustedPosition);
        }
      }

      if (isDraggingSelection && containerRef.current) {
        const rect = containerRef.current.getBoundingClientRect();
        const x = e.clientX - rect.left + containerRef.current.scrollLeft;
        const startTime = pixelToTime(Math.min(dragStartX, x));
        const endTime = pixelToTime(Math.max(dragStartX, x));
        onSelectionChange({ startTime: Math.max(0, startTime), endTime });
      }
    };

    const handleMouseUp = () => {
      if (isDraggingClip && dragClipId) {
        onClipMoveEnd(dragClipId, dragClipOriginalStart);
      }
      setIsDraggingClip(false);
      setIsDraggingSelection(false);
      setDragClipId(null);
    };

    if (isDraggingClip || isDraggingSelection) {
      window.addEventListener('mousemove', handleMouseMove);
      window.addEventListener('mouseup', handleMouseUp);
    }

    return () => {
      window.removeEventListener('mousemove', handleMouseMove);
      window.removeEventListener('mouseup', handleMouseUp);
    };
  }, [isDraggingClip, isDraggingSelection, dragClipId, dragStartX, dragClipOriginalStart, pixelToTime, clips, onClipMove, onClipMoveEnd, onSelectionChange]);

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
