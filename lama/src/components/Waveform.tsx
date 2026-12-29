import React, { useMemo } from 'react';

interface WaveformProps {
    duration: number;
    clipId: string;
    className?: string;
}

/**
 * Optimized waveform component
 * - Uses memoization to prevent re-renders
 * - Generates consistent waveform based on clipId (not random)
 * - Limits number of bars for performance
 */
export function Waveform({ duration, clipId, className = '' }: WaveformProps) {
    const waveformBars = useMemo(() => {
        // Limit bars to max 60 for performance (even for long videos)
        const maxBars = 60;
        const barCount = Math.min(Math.floor(duration * 4), maxBars);

        // Generate consistent heights based on clipId (seeded random)
        const seed = clipId.split('').reduce((acc, char) => acc + char.charCodeAt(0), 0);

        const bars = [];
        for (let i = 0; i < barCount; i++) {
            // Pseudo-random but consistent for same clipId
            const height = 20 + ((seed + i * 13) % 80);
            bars.push(height);
        }

        return bars;
    }, [duration, clipId]);

    return (
        <div className={`absolute bottom-1 left-1 right-1 h-6 flex items-end gap-px ${className}`}>
            {waveformBars.map((height, i) => (
                <div
                    key={i}
                    className="flex-1 bg-white/40 rounded-t-sm"
                    style={{ height: `${height}%` }}
                />
            ))}
        </div>
    );
}
