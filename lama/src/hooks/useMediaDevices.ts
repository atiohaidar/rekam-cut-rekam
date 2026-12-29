import { useState, useEffect, useCallback, useRef } from 'react';
import { MediaDevices } from '@/types/editor';

export function useMediaDevices() {
  const [devices, setDevices] = useState<MediaDevices>({
    videoDevices: [],
    audioDevices: [],
    selectedVideoDeviceId: null,
    selectedAudioDeviceId: null,
  });
  const [stream, setStream] = useState<MediaStream | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const [error, setError] = useState<string | null>(null);

  const enumerateDevices = useCallback(async () => {
    if (!navigator.mediaDevices) return;
    try {
      // Request permission first to get device labels
      await navigator.mediaDevices.getUserMedia({ video: true, audio: true });

      const allDevices = await navigator.mediaDevices.enumerateDevices();
      const videoDevices = allDevices.filter(d => d.kind === 'videoinput');
      const audioDevices = allDevices.filter(d => d.kind === 'audioinput');

      setDevices(prev => ({
        ...prev,
        videoDevices,
        audioDevices,
        selectedVideoDeviceId: prev.selectedVideoDeviceId || videoDevices[0]?.deviceId || null,
        selectedAudioDeviceId: prev.selectedAudioDeviceId || audioDevices[0]?.deviceId || null,
      }));
      setError(null);
    } catch (err) {
      setError('Tidak bisa mengakses kamera/mikrofon. Pastikan izin sudah diberikan.');
      console.error('Error enumerating devices:', err);
    }
  }, []);

  const selectVideoDevice = useCallback((deviceId: string) => {
    setDevices(prev => ({ ...prev, selectedVideoDeviceId: deviceId }));
  }, []);

  const selectAudioDevice = useCallback((deviceId: string) => {
    setDevices(prev => ({ ...prev, selectedAudioDeviceId: deviceId }));
  }, []);

  const getStream = useCallback(async () => {
    if (!navigator.mediaDevices || !devices.selectedVideoDeviceId || !devices.selectedAudioDeviceId) {
      return null;
    }

    try {
      // Stop existing stream using ref to avoid dependency loop
      if (streamRef.current) {
        streamRef.current.getTracks().forEach(track => track.stop());
      }

      const newStream = await navigator.mediaDevices.getUserMedia({
        video: {
          deviceId: { exact: devices.selectedVideoDeviceId },
          width: { ideal: 1920 },
          height: { ideal: 1080 },
        },
        audio: {
          deviceId: { exact: devices.selectedAudioDeviceId },
          echoCancellation: true,
          noiseSuppression: true,
        },
      });

      streamRef.current = newStream;
      setStream(newStream);
      setError(null);
      return newStream;
    } catch (err) {
      setError('Gagal membuka kamera/mikrofon dengan pengaturan yang dipilih.');
      console.error('Error getting stream:', err);
      return null;
    }
  }, [devices.selectedVideoDeviceId, devices.selectedAudioDeviceId]);

  const stopStream = useCallback(() => {
    if (streamRef.current) {
      streamRef.current.getTracks().forEach(track => track.stop());
      streamRef.current = null;
      setStream(null);
    }
  }, []);

  useEffect(() => {
    if (typeof navigator !== 'undefined' && navigator.mediaDevices) {
      enumerateDevices();
    } else {
      setError('MediaDevices API tidak tersedia. Jika menggunakan IP local, pastikan menggunakan localhost atau HTTPS.');
    }
  }, [enumerateDevices]);

  useEffect(() => {
    if (typeof navigator !== 'undefined' && navigator.mediaDevices) {
      navigator.mediaDevices.addEventListener('devicechange', enumerateDevices);
      return () => {
        navigator.mediaDevices.removeEventListener('devicechange', enumerateDevices);
      };
    }
  }, [enumerateDevices]);

  // Cleanup on unmount
  useEffect(() => {
    return () => {
      if (streamRef.current) {
        streamRef.current.getTracks().forEach(track => track.stop());
      }
    };
  }, []);

  return {
    devices,
    stream,
    error,
    selectVideoDevice,
    selectAudioDevice,
    getStream,
    stopStream,
    refreshDevices: enumerateDevices,
  };
}
