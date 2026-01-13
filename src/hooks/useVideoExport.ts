import { useState, useCallback } from 'react';
import { Clip } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';
import { downloadBlob } from '@/utils/videoExport';
// @ts-ignore
import { Muxer, ArrayBufferTarget } from 'webm-muxer';

interface UseVideoExportProps {
    clips: Clip[];
    isFFmpegLoaded: boolean;
    isFFmpegLoading: boolean;
    concatenateVideos: (blobs: Blob[], format: 'webm' | 'mp4') => Promise<Blob | null>;
    loadFFmpeg: () => Promise<boolean>;
}

export function useVideoExport({
    clips,
}: Partial<UseVideoExportProps>) {
    const { toast } = useToast();
    const [isExporting, setIsExporting] = useState(false);

    const handleExport = useCallback(async () => {
        if (!clips || clips.length === 0) return;

        setIsExporting(true);
        toast({
            title: 'Memulai Export',
            description: 'Menyiapkan engine render...',
        });

        try {
            // 1. Setup Canvas (Resolution)
            const width = 1280;
            const height = 720;
            const canvas = document.createElement('canvas');
            canvas.width = width;
            canvas.height = height;
            const ctx = canvas.getContext('2d', { willReadFrequently: true });
            if (!ctx) throw new Error('Gagal membuat canvas context');

            // 2. Setup Muxer & Encoder
            const muxer = new Muxer({
                target: new ArrayBufferTarget(),
                video: { codec: 'V_VP9', width, height, frameRate: 30 }
            });

            const encoder = new VideoEncoder({
                output: (chunk, meta) => muxer.addVideoChunk(chunk, meta),
                error: (e) => console.error('Encoder Error:', e)
            });

            encoder.configure({
                codec: 'vp09.00.10.08',
                width,
                height,
                bitrate: 3_000_000,
            });

            // 3. Setup Metadata
            const sortedClips = [...clips].sort((a, b) => a.startTime - b.startTime);
            const totalDuration = sortedClips.reduce((max, c) => Math.max(max, c.startTime + c.duration), 0);
            const fps = 30;
            const totalFrames = Math.ceil(totalDuration * fps);

            const video = document.createElement('video');
            video.width = width;
            video.height = height;
            video.muted = true;

            // 4. MAIN RENDERING LOOP
            for (let i = 0; i < totalFrames; i++) {
                const time = i / fps;

                // Progress Update every 1 second of video
                if (i % 30 === 0) {
                    const percent = Math.round((i / totalFrames) * 100);
                    // Use console for now as toasts might queue up
                    console.log(`Export progress: ${percent}%`);
                }

                // Find active clip
                const activeClip = sortedClips.find(c => time >= c.startTime && time < (c.startTime + c.duration));

                if (activeClip) {
                    const clipTime = time - activeClip.startTime;
                    const offset = activeClip.sourceOffset || 0;
                    const targetTime = offset + clipTime;

                    if (video.src !== activeClip.url) {
                        video.src = activeClip.url;
                        await new Promise((r) => { video.onloadedmetadata = r; });
                    }

                    // Seek with timeout to prevent "Stuck"
                    video.currentTime = targetTime;
                    await Promise.race([
                        new Promise(r => { video.onseeked = r; }),
                        new Promise(r => setTimeout(r, 500))
                    ]);

                    ctx.drawImage(video, 0, 0, width, height);
                } else {
                    ctx.fillStyle = 'black';
                    ctx.fillRect(0, 0, width, height);
                }

                // Create and Encode Frame
                const vFrame = new VideoFrame(canvas, { timestamp: i * (1_000_000 / fps) });
                encoder.encode(vFrame);
                vFrame.close();

                // Unblock UI every few frames
                if (i % 10 === 0) await new Promise(r => setTimeout(r, 0));
            }

            // 5. Finalize
            await encoder.flush();
            muxer.finalize();

            const { buffer } = muxer.target as ArrayBufferTarget;
            const blob = new Blob([buffer], { type: 'video/webm' });

            const timestamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, -10);
            downloadBlob(blob, `rekam-cut-${timestamp}.webm`);

            toast({ title: 'Export Berhasil!', description: 'Video tersimpan ke folder Download.' });

        } catch (error) {
            console.error('Export error:', error);
            toast({ title: 'Export Gagal', description: 'Pastikan browser mendukung WebCodecs.', variant: 'destructive' });
        } finally {
            setIsExporting(false);
        }
    }, [clips, toast]);

    return {
        isExporting,
        handleExport,
    };
}
