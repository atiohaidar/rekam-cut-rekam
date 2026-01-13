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
    loadFFmpeg: () => Promise<boolean>;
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
    loadFFmpeg,
}: UseClipEditorProps) {
    const { toast } = useToast();

    // ... (existing handlers: handleClipSelect, handleClipMove, handleClipMoveEnd, handleDelete, handleDeleteAll)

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
    }, [clips, selectedClipIds, selection, setClips, setSelectedClipIds, setSelection, pushState]);

    const handleDeleteAll = useCallback(() => {
        if (clips.length === 0) return;
        clips.forEach(clip => URL.revokeObjectURL(clip.url));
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

        /* 
         * VIRTUAL CUTTING LOGIC (No FFmpeg)
         * - Creates two clips sharing the same source Blob/URL
         * - Uses sourceOffset to define start point in source video
         */

        const relativeCutTime = cutTime - clipToCut.startTime;
        const currentOffset = clipToCut.sourceOffset || 0;

        // Clip 1: Same start, shorter duration
        const firstClip: Clip = {
            ...clipToCut,
            id: `clip-${Date.now()}-1`,
            duration: relativeCutTime,
            // sourceOffset remains same
        };

        // Clip 2: Starts later, remaining duration
        const secondClip: Clip = {
            ...clipToCut,
            id: `clip-${Date.now()}-2`,
            startTime: cutTime,
            sourceOffset: currentOffset + relativeCutTime,
            duration: clipToCut.duration - relativeCutTime,
        };

        const updatedClips = clips.map(clip =>
            clip.id === clipToCut.id ? null : clip
        ).filter(Boolean) as Clip[];

        updatedClips.push(firstClip, secondClip);
        updatedClips.sort((a, b) => a.startTime - b.startTime);

        // Note: The original clip's URL is reused, so we don't revoke it.

        setClips(updatedClips);
        setSelectedClipIds([]);
        pushState(updatedClips);

        toast({
            title: 'Berhasil Dipotong',
            description: 'Klip telah dipisah (Virtual Cut).',
        });
    }, [clips, selectedClipIds, playheadPosition, setClips, setSelectedClipIds, pushState, toast]);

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

            // Only update history if changes were made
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

    return {
        handleClipSelect,
        handleClipMove,
        handleClipMoveEnd,
        handleDelete,
        handleDeleteAll,
        handleCut,
        handleCompact,
    };
}
