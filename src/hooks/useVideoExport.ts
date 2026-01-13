import { useState, useCallback } from 'react';
import { Clip } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';
import { downloadBlob, getClipsForExport } from '@/utils/videoExport';

interface UseVideoExportProps {
    clips: Clip[];
    isFFmpegLoaded: boolean;
    isFFmpegLoading: boolean;
    concatenateVideos: (blobs: Blob[], format: 'webm' | 'mp4') => Promise<Blob | null>;
}

export function useVideoExport({
    clips,
    isFFmpegLoaded,
    isFFmpegLoading,
    concatenateVideos,
}: UseVideoExportProps) {
    const { toast } = useToast();
    const [isExporting, setIsExporting] = useState(false);

    const handleExport = useCallback(async () => {
        if (clips.length === 0) return;

        if (!isFFmpegLoaded) {
            toast({
                title: 'FFmpeg Belum Siap',
                description: isFFmpegLoading ? 'FFmpeg sedang dimuat, tunggu sebentar...' : 'FFmpeg gagal dimuat. Refresh halaman dan coba lagi.',
                variant: 'destructive',
            });
            return;
        }

        setIsExporting(true);

        try {
            toast({
                title: 'Mengekspor Video',
                description: 'Sedang memproses dan menggabungkan klip...',
            });

            const clipBlobs = getClipsForExport(clips);
            const exportedBlob = await concatenateVideos(clipBlobs, 'mp4');

            if (!exportedBlob) {
                throw new Error('Gagal mengekspor video');
            }

            const timestamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, -5);
            const filename = `recording-${timestamp}.mp4`;

            downloadBlob(exportedBlob, filename);

            toast({
                title: 'Export Berhasil',
                description: 'Video MP4 telah diunduh ke perangkat Anda',
            });
        } catch (error) {
            console.error('Export error:', error);
            toast({
                title: 'Export Gagal',
                description: error instanceof Error ? error.message : 'Terjadi kesalahan saat mengekspor',
                variant: 'destructive',
            });
        } finally {
            setIsExporting(false);
        }
    }, [clips, isFFmpegLoaded, isFFmpegLoading, concatenateVideos, toast]);

    return {
        isExporting,
        handleExport,
    };
}
