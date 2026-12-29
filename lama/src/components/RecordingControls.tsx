import React from 'react';
import { Circle, Square } from 'lucide-react';
import { Button } from '@/components/ui/button';

interface RecordingControlsProps {
  isRecording: boolean;
  formattedDuration: string;
  canRecord: boolean;
  onStartRecording: () => void;
  onStopRecording: () => void;
}

export function RecordingControls({
  isRecording,
  formattedDuration,
  canRecord,
  onStartRecording,
  onStopRecording,
}: RecordingControlsProps) {
  return (
    <div className="flex items-center justify-center gap-4 p-4 bg-card rounded-xl border border-border">
      {isRecording ? (
        <>
          <div className="flex items-center gap-2 px-4 py-2 rounded-lg bg-recording/10 border border-recording/30">
            <span className="w-2.5 h-2.5 rounded-full bg-recording animate-pulse" />
            <span className="font-mono text-lg font-medium text-recording">
              {formattedDuration}
            </span>
          </div>
          <Button
            onClick={onStopRecording}
            className="h-14 w-14 rounded-full bg-recording hover:bg-recording/90 text-white"
          >
            <Square className="h-6 w-6 fill-current" />
          </Button>
        </>
      ) : (
        <Button
          onClick={onStartRecording}
          disabled={!canRecord}
          className="h-14 w-14 rounded-full control-btn-primary disabled:opacity-50"
        >
          <Circle className="h-6 w-6 fill-current" />
        </Button>
      )}
      
      {!isRecording && (
        <span className="text-sm text-muted-foreground">
          {canRecord ? 'Tekan untuk mulai merekam' : 'Pilih perangkat terlebih dahulu'}
        </span>
      )}
    </div>
  );
}
