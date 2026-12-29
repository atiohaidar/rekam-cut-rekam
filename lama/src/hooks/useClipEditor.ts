import { useCallback, useState } from 'react';
import { Clip, Selection } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';
import { useEditorHistory } from './useEditorHistory';

interface UseClipEditorArgs {
    clips: Clip[];
    setClips: React.Dispatch<React.SetStateAction<Clip[]>>;
    playheadPosition: number;
    splitVideoAtTime?: (blob: Blob, splitTime: number, totalDuration: number) => Promise<{ firstPart: Blob; secondPart: Blob } | null>;
    isFFmpegLoaded?: boolean;
}

export function useClipEditor({
    clips,
    setClips,
    playheadPosition,
    splitVideoAtTime,
    isFFmpegLoaded = false,
}: UseClipEditorArgs) {
    const { toast } = useToast();
    const [selectedClipIds, setSelectedClipIds] = useState<string[]>([]);
    const [selection, setSelection] = useState<Selection | null>(null);
    const { canUndo, canRedo, pushState, undo, redo } = useEditorHistory(clips);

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
    }, []);

    const handleClipMove = useCallback((clipId: string, newStartTime: number) => {
        setClips(prev => {
            const updated = prev.map(c => ({ ...c }));
            const movedClip = updated.find(c => c.id === clipId);

            if (!movedClip) return prev;

            movedClip.startTime = newStartTime;

            const others = updated.filter(c => c.id !== clipId).sort((a, b) => a.startTime - b.startTime);

            const resolveCollision = (pusher: Clip) => {
                const pusherEnd = pusher.startTime + pusher.duration;
                const collisions = others.filter(c =>
                    c.id !== pusher.id &&
                    c.startTime < pusherEnd &&
                    c.startTime + c.duration > pusher.startTime
                );

                collisions.forEach(victim => {
                    if (victim.startTime < pusherEnd) {
                        const offset = pusherEnd - victim.startTime;
                        victim.startTime = pusherEnd;
                        resolveCollision(victim);
                    }
                });
            };

            resolveCollision(movedClip);
            return updated;
        });
    }, [setClips]);

    const handleClipMoveEnd = useCallback((clipId: string, originalStartTime: number) => {
        const clip = clips.find(c => c.id === clipId);
        if (clip && Math.abs(clip.startTime - originalStartTime) > 0.01) {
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
                if (clip.startTime >= selection.startTime && clipEnd <= selection.endTime) return [];
                if (clipEnd <= selection.startTime || clip.startTime >= selection.endTime) return [clip];
                return [];
            });
            setClips(updatedClips);
            setSelection(null);
            pushState(updatedClips);
        }
    }, [clips, selectedClipIds, selection, setClips, pushState]);

    const handleDeleteAll = useCallback(() => {
        if (clips.length === 0) return;
        setClips([]);
        setSelectedClipIds([]);
        setSelection(null);
        pushState([]);
        toast({
            title: 'Semua Dihapus',
            description: 'Semua klip telah dihapus dari timeline',
        });
    }, [clips, setClips, pushState, toast]);

    const handleCut = useCallback(async () => {
        let clipIdToCut = selectedClipIds[0];

        if (!clipIdToCut) {
            const clipUnderPlayhead = clips.find(c =>
                playheadPosition >= c.startTime && playheadPosition < (c.startTime + c.duration)
            );
            if (clipUnderPlayhead) {
                clipIdToCut = clipUnderPlayhead.id;
            }
        }

        if (!clipIdToCut) {
            toast({
                title: 'Pilih Klip',
                description: 'Pilih klip atau letakkan playhead di atas video untuk dipotong',
            });
            return;
        }

        const clipToCut = clips.find(c => c.id === clipIdToCut);
        if (!clipToCut) return;

        const cutTime = playheadPosition;
        const clipEnd = clipToCut.startTime + clipToCut.duration;

        if (cutTime <= clipToCut.startTime || cutTime >= clipEnd) {
            toast({ title: 'Posisi Tidak Valid', description: 'Garis merah harus berada di dalam video' });
            return;
        }

        const relativeCutTime = cutTime - clipToCut.startTime;

        // REAL CUT with FFmpeg
        if (isFFmpegLoaded && splitVideoAtTime && clipToCut.blob) {
            toast({ title: 'Memproses Potongan...', description: 'Mohon tunggu sebentar...' });

            try {
                // We need the absolute time within the original source
                const absoluteSplitTime = (clipToCut.sourceOffset || 0) + relativeCutTime;
                const result = await splitVideoAtTime(clipToCut.blob, absoluteSplitTime, clipToCut.duration + (clipToCut.sourceOffset || 0));

                if (result) {
                    const firstClip: Clip = {
                        ...clipToCut,
                        id: `clip-${Date.now()}-1`,
                        blob: result.firstPart,
                        url: URL.createObjectURL(result.firstPart),
                        duration: relativeCutTime,
                        sourceOffset: 0 // New file starts at 0
                    };

                    const secondClip: Clip = {
                        ...clipToCut,
                        id: `clip-${Date.now()}-2`,
                        startTime: cutTime,
                        blob: result.secondPart,
                        url: URL.createObjectURL(result.secondPart),
                        duration: clipToCut.duration - relativeCutTime,
                        sourceOffset: 0 // New file starts at 0
                    };

                    const updatedClips = clips.filter(c => c.id !== clipToCut.id);
                    updatedClips.push(firstClip, secondClip);
                    updatedClips.sort((a, b) => a.startTime - b.startTime);

                    setClips(updatedClips);
                    setSelectedClipIds([]);
                    pushState(updatedClips);
                    toast({ title: 'Berhasil!', description: 'Video berhasil dipotong fisiknya.' });
                    return;
                }
            } catch (err) {
                console.error('FFmpeg Cut Error:', err);
                toast({ title: 'Error', description: 'Gagal memotong video, menggunakan virtual cut sebagai backup.', variant: 'destructive' });
            }
        }

        // VIRTUAL CUT (Backup if FFmpeg fails or not loaded)
        const currentOffset = clipToCut.sourceOffset || 0;
        const firstClip: Clip = { ...clipToCut, id: `clip-${Date.now()}-1`, duration: relativeCutTime };
        const secondClip: Clip = {
            ...clipToCut,
            id: `clip-${Date.now()}-2`,
            startTime: cutTime,
            sourceOffset: currentOffset + relativeCutTime,
            duration: clipToCut.duration - relativeCutTime,
        };

        const updatedClips = clips.map(clip => clip.id === clipToCut.id ? null : clip).filter(Boolean) as Clip[];
        updatedClips.push(firstClip, secondClip);
        updatedClips.sort((a, b) => a.startTime - b.startTime);

        setClips(updatedClips);
        setSelectedClipIds([]);
        pushState(updatedClips);

        toast({ title: 'Virtual Cut', description: 'Dipisahkan secara visual (Non-FFmpeg).' });
    }, [clips, selectedClipIds, playheadPosition, setClips, pushState, toast, isFFmpegLoaded, splitVideoAtTime]);

    const handleCompact = useCallback(() => {
        if (clips.length === 0) return;

        setClips(prev => {
            const sorted = [...prev].sort((a, b) => a.startTime - b.startTime);
            let currentTime = 0;
            const compacted = sorted.map(clip => {
                const newClip = { ...clip, startTime: currentTime };
                currentTime += clip.duration;
                return newClip;
            });

            const hasChanges = compacted.some((c, i) => Math.abs(c.startTime - sorted[i].startTime) > 0.001);
            if (hasChanges) {
                pushState(compacted);
                toast({
                    title: 'Timeline Dirapatkan',
                    description: 'Semua klip telah dirapatkan ke awal waktu',
                });
                return compacted;
            }
            return prev;
        });
    }, [clips, setClips, pushState, toast]);

    const handleUndo = useCallback(() => {
        const previousClips = undo();
        if (previousClips) {
            setClips(previousClips);
        }
    }, [undo, setClips]);

    const handleRedo = useCallback(() => {
        const nextClips = redo();
        if (nextClips) {
            setClips(nextClips);
        }
    }, [redo, setClips]);

    return {
        selectedClipIds,
        setSelectedClipIds,
        selection,
        setSelection,
        handleClipSelect,
        handleClipMove,
        handleClipMoveEnd,
        handleDelete,
        handleDeleteAll,
        handleCut,
        handleCompact,
        canUndo,
        canRedo,
        handleUndo,
        handleRedo,
        pushState,
    };
}

