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
    console.log('useRecorder: startRecording called');
    return new Promise((resolve, reject) => {
      try {
        // 1. Validate Stream
        if (!stream.active) {
          throw new Error('Stream is not active. Please refresh camera.');
        }
        const videoTracks = stream.getVideoTracks();
        if (videoTracks.length === 0 || videoTracks[0].readyState === 'ended') {
          throw new Error('Video track is missing or ended');
        }

        // 2. Select MimeType with degradation preference
        let options: MediaRecorderOptions = { mimeType: 'video/webm;codecs=vp9,opus' };

        // Browser support check sequence
        if (!MediaRecorder.isTypeSupported(options.mimeType!)) {
          console.warn(`MimeType ${options.mimeType} not supported, trying VP8`);
          options = { mimeType: 'video/webm;codecs=vp8,opus' };

          if (!MediaRecorder.isTypeSupported(options.mimeType!)) {
            console.warn(`VP8 not supported, trying default webm`);
            options = { mimeType: 'video/webm' };

            if (!MediaRecorder.isTypeSupported(options.mimeType!)) {
              console.warn(`WebM not supported, trying MP4 (Safari)`);
              options = { mimeType: 'video/mp4' };

              if (!MediaRecorder.isTypeSupported(options.mimeType!)) {
                console.log('Letting browser choose default mimetype');
                options = {}; // Ultimate fallback to browser default
              }
            }
          }
        }

        console.log('useRecorder: Using mimetype:', options.mimeType || 'browser-default');

        // 3. Create Recorder
        const mediaRecorder = new MediaRecorder(stream, options);

        chunksRef.current = [];
        mediaRecorderRef.current = mediaRecorder;

        mediaRecorder.ondataavailable = (e) => {
          if (e.data.size > 0) {
            chunksRef.current.push(e.data);
          }
        };

        mediaRecorder.onstart = () => {
          console.log('useRecorder: started successfully');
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
          reject(new Error('Recording failed: ' + (e as any).error?.message || 'Unknown error'));
        };

        // 4. Start Recording with Try-Catch for Sync Errors
        try {
          mediaRecorder.start(100);
        } catch (startError) {
          console.error('Failed to start MediaRecorder:', startError);
          // Special handling for NotSupportedError even if type check passed
          throw new Error(`Failed to start recording. Codec issue or hardware limitation. (${(startError as Error).message})`);
        }

      } catch (err) {
        console.error('useRecorder: Create/Start error', err);
        reject(err);
      }
    });
  }, []);

  const stopRecording = useCallback((): Promise<Clip | null> => {
    console.log('useRecorder: stopRecording called');
    return new Promise((resolve) => {
      const mediaRecorder = mediaRecorderRef.current;
      console.log('useRecorder: mediaRecorder state:', mediaRecorder?.state);
      console.log('useRecorder: chunks collected:', chunksRef.current.length);

      if (!mediaRecorder || mediaRecorder.state === 'inactive') {
        console.warn('useRecorder: Recorder inactive or null, returning null');
        resolve(null);
        return;
      }

      if (durationIntervalRef.current) {
        clearInterval(durationIntervalRef.current);
        durationIntervalRef.current = null;
      }

      mediaRecorder.onstop = () => {
        console.log('useRecorder: onstop', chunksRef.current.length, 'chunks');

        if (chunksRef.current.length === 0) {
          console.warn('useRecorder: No data chunks recorded');
          // Attempt to return what we have, or empty blob
        }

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

      try {
        mediaRecorder.stop();
      } catch (e) {
        console.error('Error stopping recorder:', e);
        resolve(null);
      }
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
