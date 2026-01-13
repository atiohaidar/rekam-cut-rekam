import { useState, useEffect, useRef } from 'react';
import { Clip } from '@/types/editor';
import { useToast } from '@/hooks/use-toast';
import {
    saveClipsToIndexedDB,
    loadClipsFromIndexedDB,
    clearClipsFromIndexedDB,
    migrateFromLocalStorage
} from '@/utils/indexedDBStorage';

export function useClipStorage() {
    const { toast } = useToast();
    const [clips, setClips] = useState<Clip[]>([]);
    const [isLoaded, setIsLoaded] = useState(false);
    const saveTimeoutRef = useRef<NodeJS.Timeout | null>(null);

    // Load clips from storage on mount
    useEffect(() => {
        const loadSavedClips = async () => {
            await migrateFromLocalStorage();
            const savedClips = await loadClipsFromIndexedDB();

            if (savedClips.length > 0) {
                setClips(savedClips);
                toast({
                    title: 'Proyek Dimuat',
                    description: `${savedClips.length} klip berhasil dimuat dari penyimpanan`,
                });
            }
            setIsLoaded(true);
        };
        loadSavedClips();
    }, [toast]);

    // Auto-save clips whenever they change (debounced)
    useEffect(() => {
        if (!isLoaded) return;

        // Clear existing timeout
        if (saveTimeoutRef.current) {
            clearTimeout(saveTimeoutRef.current);
        }

        // Set new timeout for debounced save
        saveTimeoutRef.current = setTimeout(() => {
            saveClipsToIndexedDB(clips);
        }, 500);

        // Cleanup on unmount
        return () => {
            if (saveTimeoutRef.current) {
                clearTimeout(saveTimeoutRef.current);
            }
        };
    }, [clips, isLoaded]);

    const clearStorage = async () => {
        await clearClipsFromIndexedDB();
    };

    return {
        clips,
        setClips,
        isLoaded,
        clearStorage,
    };
}
