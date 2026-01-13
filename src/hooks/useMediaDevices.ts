import { useState, useEffect, useCallback } from 'react';
import { MediaDevices } from '@/types/editor';

export function useMediaDevices() {
  const [devices, setDevices] = useState<MediaDevices>({
    videoDevices: [],
    audioDevices: [],
    selectedVideoDeviceId: null,
    selectedAudioDeviceId: null,
  });
  const [stream, setStream] = useState<MediaStream | null>(null);
  const [error, setError] = useState<string | null>(null);

  const enumerateDevices = useCallback(async () => {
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
    if (!devices.selectedVideoDeviceId || !devices.selectedAudioDeviceId) {
      return null;
    }

    try {
      // Stop existing stream
      if (stream) {
        stream.getTracks().forEach(track => track.stop());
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

      setStream(newStream);
      setError(null);
      return newStream;
    } catch (err) {
      setError('Gagal membuka kamera/mikrofon dengan pengaturan yang dipilih.');
      console.error('Error getting stream:', err);
      return null;
    }
  }, [devices.selectedVideoDeviceId, devices.selectedAudioDeviceId, stream]);

  const stopStream = useCallback(() => {
    if (stream) {
      stream.getTracks().forEach(track => track.stop());
      setStream(null);
    }
  }, [stream]);

  useEffect(() => {
    enumerateDevices();
  }, [enumerateDevices]);

  useEffect(() => {
    navigator.mediaDevices.addEventListener('devicechange', enumerateDevices);
    return () => {
      navigator.mediaDevices.removeEventListener('devicechange', enumerateDevices);
    };
  }, [enumerateDevices]);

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
