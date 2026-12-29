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
    concatenateVideos,
}: Partial<UseVideoExportProps>) {
    const { toast } = useToast();
    const [isExporting, setIsExporting] = useState(false);

    const handleExport = useCallback(async () => {
        if (!clips || clips.length === 0) return;

        // Ensure clips are sorted by their timeline position
        const sortedClips = [...clips].sort((a, b) => a.startTime - b.startTime);

        setIsExporting(true);
        toast({
            title: 'Memulai Export',
            description: 'Menggabungkan video dengan FFmpeg...',
        });

        try {
            // Get all clip blobs
            const clipBlobs = sortedClips.map(c => c.blob).filter(Boolean) as Blob[];

            if (clipBlobs.length !== sortedClips.length) {
                throw new Error('Beberapa klip rusak atau hilang.');
            }

            if (!concatenateVideos) {
                throw new Error('FFmpeg function not available');
            }

            // Use FFmpeg to concatenate
            // This preserves audio and strictly follows the source resolution
            const finalBlob = await concatenateVideos(clipBlobs, 'webm');

            if (!finalBlob) {
                throw new Error('Gagal menggabungkan video.');
            }

            const timestamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, -10);
            downloadBlob(finalBlob, `rekam-cut-export-${timestamp}.webm`);

            toast({ title: 'Export Berhasil!', description: 'Video tersimpan ke folder Download.' });

        } catch (error) {
            console.error('Export error:', error);
            const msg = error instanceof Error ? error.message : 'Terjadi kesalahan saat export.';
            toast({ title: 'Export Gagal', description: msg, variant: 'destructive' });
        } finally {
            setIsExporting(false);
        }
    }, [clips, toast, concatenateVideos]);

    return {
        isExporting,
        handleExport,
    };
}
