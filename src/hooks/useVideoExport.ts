import { useState, useCallback } from 'react';
import { Clip } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';
import { downloadBlob, getClipsForExport } from '@/utils/videoExport';

interface UseVideoExportProps {
    clips: Clip[];
    isFFmpegLoaded: boolean;
    isFFmpegLoading: boolean;
    concatenateVideos: (blobs: Blob[], format: 'webm' | 'mp4') => Promise<Blob | null>;
    loadFFmpeg: () => Promise<boolean>;
}

export function useVideoExport({
    clips,
    isFFmpegLoaded,
    isFFmpegLoading,
    concatenateVideos,
    loadFFmpeg,
}: UseVideoExportProps) {
    const { toast } = useToast();
    const [isExporting, setIsExporting] = useState(false);

    const handleExport = useCallback(async () => {
        if (clips.length === 0) return;

        // In Lite Mode (No FFmpeg), we cannot concatenate videos easily
        toast({
            title: 'Export Tidak Tersedia',
            description: 'Fitur export dimatikan dalam mode Lite (Tanpa FFmpeg). Kami menyarankan merekam layar playback jika membutuhkan hasil gabungan.',
            variant: 'default',
        });

        // Optionally, we could implement a "Download Individual Clips" feature here later
    }, [clips, toast]);

    return {
        isExporting,
        handleExport,
    };
}
