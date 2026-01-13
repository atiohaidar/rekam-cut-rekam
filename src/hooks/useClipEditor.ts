import { useCallback } from 'react';
import { Clip, Selection } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';

interface UseClipEditorProps {
    clips: Clip[];
    setClips: React.Dispatch<React.SetStateAction<Clip[]>>;
    selectedClipIds: string[];
    setSelectedClipIds: React.Dispatch<React.SetStateAction<string[]>>;
    selection: Selection | null;
    setSelection: (selection: Selection | null) => void;
    playheadPosition: number;
    pushState: (clips: Clip[]) => void;
    isFFmpegLoaded: boolean;
    isFFmpegLoading: boolean;
    splitVideoAtTime: (blob: Blob, time: number, duration: number) => Promise<{ firstPart: Blob; secondPart: Blob } | null>;
}

export function useClipEditor({
    clips,
    setClips,
    selectedClipIds,
    setSelectedClipIds,
    selection,
    setSelection,
    playheadPosition,
    pushState,
    isFFmpegLoaded,
    isFFmpegLoading,
    splitVideoAtTime,
}: UseClipEditorProps) {
    const { toast } = useToast();

    const handleClipSelect = useCallback((clipId: string, multi?: boolean) => {
        setSelectedClipIds(prev => {
            if (multi) {
                return prev.includes(clipId)
                    ? prev.filter(id => id !== clipId)
                    : [...prev, clipId];
            }
            return [clipId];
        });
        setSelection(null);
    }, [setSelectedClipIds, setSelection]);

    const handleClipMove = useCallback((clipId: string, newStartTime: number) => {
        setClips(prev => {
            const updated = prev.map(clip =>
                clip.id === clipId ? { ...clip, startTime: newStartTime } : clip
            );
            return updated;
        });
    }, [setClips]);

    const handleClipMoveEnd = useCallback((clipId: string, originalStartTime: number) => {
        const clip = clips.find(c => c.id === clipId);
        if (clip && clip.startTime !== originalStartTime) {
            pushState(clips);
        }
    }, [clips, pushState]);

    const handleDelete = useCallback(() => {
        if (selectedClipIds.length > 0) {
            const updatedClips = clips.filter(c => !selectedClipIds.includes(c.id));
            setClips(updatedClips);
            setSelectedClipIds([]);
            pushState(updatedClips);
        } else if (selection && selection.endTime > selection.startTime) {
            const updatedClips = clips.flatMap(clip => {
                const clipEnd = clip.startTime + clip.duration;

                if (clip.startTime >= selection.startTime && clipEnd <= selection.endTime) {
                    return [];
                }

                if (clipEnd <= selection.startTime || clip.startTime >= selection.endTime) {
                    return [clip];
                }

                return [];
            });

            setClips(updatedClips);
            setSelection(null);
            pushState(updatedClips);
        }
    }, [clips, selectedClipIds, selection, setClips, setSelectedClipIds, setSelection, pushState]);

    const handleDeleteAll = useCallback(() => {
        if (clips.length === 0) return;

        clips.forEach(clip => {
            URL.revokeObjectURL(clip.url);
        });

        setClips([]);
        setSelectedClipIds([]);
        setSelection(null);

        toast({
            title: 'Semua Dihapus',
            description: 'Semua klip telah dihapus dari timeline',
        });
    }, [clips, setClips, setSelectedClipIds, setSelection, toast]);

    const handleCut = useCallback(async () => {
        if (selectedClipIds.length !== 1) {
            toast({
                title: 'Pilih Satu Klip',
                description: 'Pilih tepat satu klip untuk dipotong',
                variant: 'default',
            });
            return;
        }

        const clipToCut = clips.find(c => c.id === selectedClipIds[0]);
        if (!clipToCut) return;

        const cutTime = playheadPosition;
        const clipEnd = clipToCut.startTime + clipToCut.duration;

        if (cutTime <= clipToCut.startTime || cutTime >= clipEnd) {
            toast({
                title: 'Posisi Tidak Valid',
                description: 'Playhead harus berada di dalam klip yang dipilih',
                variant: 'default',
            });
            return;
        }

        if (!isFFmpegLoaded) {
            toast({
                title: 'FFmpeg Belum Siap',
                description: isFFmpegLoading ? 'FFmpeg sedang dimuat...' : 'FFmpeg gagal dimuat. Coba refresh halaman.',
                variant: 'destructive',
            });
            return;
        }

        toast({
            title: 'Memotong Video',
            description: 'Sedang memproses pemotongan video...',
        });

        try {
            const relativeTime = cutTime - clipToCut.startTime;
            const result = await splitVideoAtTime(clipToCut.blob, relativeTime, clipToCut.duration);

            if (!result) {
                throw new Error('Gagal memotong video');
            }

            const { firstPart, secondPart } = result;

            const firstClip: Clip = {
                id: `clip-${Date.now()}-1`,
                blob: firstPart,
                url: URL.createObjectURL(firstPart),
                startTime: clipToCut.startTime,
                duration: relativeTime,
            };

            const secondClip: Clip = {
                id: `clip-${Date.now()}-2`,
                blob: secondPart,
                url: URL.createObjectURL(secondPart),
                startTime: cutTime,
                duration: clipToCut.duration - relativeTime,
            };

            const updatedClips = clips.map(clip =>
                clip.id === clipToCut.id ? null : clip
            ).filter(Boolean) as Clip[];

            updatedClips.push(firstClip, secondClip);
            updatedClips.sort((a, b) => a.startTime - b.startTime);

            URL.revokeObjectURL(clipToCut.url);

            setClips(updatedClips);
            setSelectedClipIds([]);
            pushState(updatedClips);

            toast({
                title: 'Pemotongan Berhasil',
                description: 'Klip telah dipotong menjadi dua bagian',
            });
        } catch (error) {
            console.error('Error cutting video:', error);
            toast({
                title: 'Pemotongan Gagal',
                description: error instanceof Error ? error.message : 'Terjadi kesalahan saat memotong video',
                variant: 'destructive',
            });
        }
    }, [clips, selectedClipIds, playheadPosition, isFFmpegLoaded, isFFmpegLoading, splitVideoAtTime, setClips, setSelectedClipIds, pushState, toast]);

    return {
        handleClipSelect,
        handleClipMove,
        handleClipMoveEnd,
        handleDelete,
        handleDeleteAll,
        handleCut,
    };
}
