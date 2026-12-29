import { useState, useEffect, useCallback } from 'react';
import { Clip } from '@/types/editor';

interface UsePlaybackProps {
    clips: Clip[];
}

export function usePlayback({ clips }: UsePlaybackProps) {
    const [playheadPosition, setPlayheadPosition] = useState(0);
    const [isPlaying, setIsPlaying] = useState(false);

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

    const handlePlayPause = useCallback(() => {
        if (clips.length === 0) return;
        setIsPlaying(prev => !prev);
    }, [clips.length]);

    return {
        playheadPosition,
        setPlayheadPosition,
        isPlaying,
        setIsPlaying,
        handlePlayPause,
    };
}
