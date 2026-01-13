import { useState, useCallback, useEffect } from 'react';
import { Clip } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';

interface UseRecordingManagerProps {
    clips: Clip[];
    setClips: React.Dispatch<React.SetStateAction<Clip[]>>;
    pushState: (clips: Clip[]) => void;
    currentStream: MediaStream | null;
    startRecording: (stream: MediaStream) => Promise<void>;
    stopRecording: () => Promise<Clip | null>;
    setIsPlaying: (playing: boolean) => void;
    isRecording: boolean;
    recordingDuration: number;
}

export function useRecordingManager({
    clips,
    setClips,
    pushState,
    currentStream,
    startRecording,
    stopRecording,
    setIsPlaying,
    isRecording,
    recordingDuration,
}: UseRecordingManagerProps) {
    const { toast } = useToast();
    const [recordingClipId, setRecordingClipId] = useState<string | null>(null);

    // Update recording clip duration in real-time
    useEffect(() => {
        if (!isRecording || !recordingClipId) return;

        setClips(prev => prev.map(clip => {
            if (clip.id === recordingClipId) {
                return { ...clip, duration: recordingDuration };
            }
            return clip;
        }));
    }, [isRecording, recordingClipId, recordingDuration, setClips]);

    const handleStartRecording = useCallback(async () => {
        console.log('Starting recording attempt...');

        if (!currentStream) {
            toast({
                title: 'Error',
                description: 'Tidak ada stream kamera yang aktif. Pastikan kamera menyala.',
                variant: 'destructive',
            });
            return;
        }

        // Check if stream is active
        if (!currentStream.active) {
            toast({
                title: 'Error',
                description: 'Stream kamera tidak aktif. Coba refresh perangkat.',
                variant: 'destructive',
            });
            return;
        }

        try {
            await startRecording(currentStream);
            setIsPlaying(false);

            // Create a temporary clip for real-time visualization
            const lastEnd = clips.reduce((max, clip) =>
                Math.max(max, clip.startTime + clip.duration), 0
            );

            const tempClipId = `clip-${Date.now()}`;
            const tempClip: Clip = {
                id: tempClipId,
                blob: new Blob(), // Empty blob, will be replaced when recording stops
                url: '', // Empty URL, will be replaced when recording stops
                startTime: lastEnd,
                duration: 0, // Will be updated in real-time
            };

            setRecordingClipId(tempClipId);
            setClips(prev => [...prev, tempClip]);
            console.log('Recording started successfully with temp clip:', tempClipId);

        } catch (error) {
            console.error('Failed to start recording:', error);
            toast({
                title: 'Error',
                description: 'Gagal memulai rekaman: ' + (error instanceof Error ? error.message : 'Unknown error'),
                variant: 'destructive',
            });
        }
    }, [currentStream, startRecording, setIsPlaying, clips, setClips, toast]);

    const handleStopRecording = useCallback(async () => {
        console.log('Stopping recording...');

        try {
            const newClip = await stopRecording();

            if (newClip && recordingClipId) {
                console.log('Got new clip, replacing temp clip:', recordingClipId);

                // Replace the temporary clip with the actual recorded clip
                const updatedClips = clips.map(clip => {
                    if (clip.id === recordingClipId) {
                        return {
                            ...newClip,
                            id: recordingClipId, // Keep the same ID
                            startTime: clip.startTime, // Keep the same start time
                        };
                    }
                    return clip;
                });

                setClips(updatedClips);
                setRecordingClipId(null);
                pushState(updatedClips);

                toast({
                    title: 'Rekaman Selesai',
                    description: `Klip berdurasi ${Math.round(newClip.duration)} detik ditambahkan ke timeline`,
                });
            } else if (newClip) {
                // Fallback if recordingClipId is lost but we have a clip
                console.warn('Recording ID lost, appending new clip');
                const lastEnd = clips.reduce((max, clip) =>
                    Math.max(max, clip.startTime + clip.duration), 0
                );
                newClip.startTime = lastEnd;
                setClips(prev => [...prev, newClip]);
                pushState([...clips, newClip]);
            } else {
                console.warn('No clip returned from stopRecording');
                // Clean up empty temp clip if it exists
                if (recordingClipId) {
                    setClips(prev => prev.filter(c => c.id !== recordingClipId));
                    setRecordingClipId(null);
                }
            }
        } catch (error) {
            console.error('Error stopping recording:', error);
            toast({
                title: 'Error',
                description: 'Gagal menyimpan rekaman.',
                variant: 'destructive',
            });
            // Clean up on error
            if (recordingClipId) {
                setClips(prev => prev.filter(c => c.id !== recordingClipId));
                setRecordingClipId(null);
            }
        }
    }, [clips, recordingClipId, stopRecording, setClips, pushState, toast]);

    return {
        recordingClipId,
        setRecordingClipId,
        handleStartRecording,
        handleStopRecording,
    };
}
