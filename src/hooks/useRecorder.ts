import { useState, useRef, useCallback } from 'react';
import { Clip } from '@/types/editor';

export function useRecorder() {
  const [isRecording, setIsRecording] = useState(false);
  const [recordingDuration, setRecordingDuration] = useState(0);
  const mediaRecorderRef = useRef<MediaRecorder | null>(null);
  const chunksRef = useRef<Blob[]>([]);
  const startTimeRef = useRef<number>(0);
  const durationIntervalRef = useRef<number | null>(null);

  const startRecording = useCallback((stream: MediaStream): Promise<void> => {
    return new Promise((resolve, reject) => {
      try {
        const mediaRecorder = new MediaRecorder(stream, {
          mimeType: 'video/webm;codecs=vp9,opus',
        });

        chunksRef.current = [];
        mediaRecorderRef.current = mediaRecorder;

        mediaRecorder.ondataavailable = (e) => {
          if (e.data.size > 0) {
            chunksRef.current.push(e.data);
          }
        };

        mediaRecorder.onstart = () => {
          setIsRecording(true);
          startTimeRef.current = Date.now();
          setRecordingDuration(0);
          
          durationIntervalRef.current = window.setInterval(() => {
            setRecordingDuration(Math.floor((Date.now() - startTimeRef.current) / 1000));
          }, 100);
          
          resolve();
        };

        mediaRecorder.onerror = (e) => {
          console.error('MediaRecorder error:', e);
          reject(new Error('Recording failed'));
        };

        mediaRecorder.start(100); // Collect data every 100ms
      } catch (err) {
        reject(err);
      }
    });
  }, []);

  const stopRecording = useCallback((): Promise<Clip | null> => {
    return new Promise((resolve) => {
      const mediaRecorder = mediaRecorderRef.current;
      
      if (!mediaRecorder || mediaRecorder.state === 'inactive') {
        resolve(null);
        return;
      }

      if (durationIntervalRef.current) {
        clearInterval(durationIntervalRef.current);
        durationIntervalRef.current = null;
      }

      mediaRecorder.onstop = () => {
        const blob = new Blob(chunksRef.current, { type: 'video/webm' });
        const url = URL.createObjectURL(blob);
        const duration = (Date.now() - startTimeRef.current) / 1000;

        const clip: Clip = {
          id: `clip-${Date.now()}`,
          blob,
          url,
          startTime: 0, // Will be set by the editor
          duration,
        };

        setIsRecording(false);
        setRecordingDuration(0);
        chunksRef.current = [];
        mediaRecorderRef.current = null;

        resolve(clip);
      };

      mediaRecorder.stop();
    });
  }, []);

  const formatDuration = (seconds: number): string => {
    const mins = Math.floor(seconds / 60);
    const secs = seconds % 60;
    return `${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}`;
  };

  return {
    isRecording,
    recordingDuration,
    formattedDuration: formatDuration(recordingDuration),
    startRecording,
    stopRecording,
  };
}
