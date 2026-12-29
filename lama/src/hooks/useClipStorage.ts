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
    const usedUrlsRef = useRef<Set<string>>(new Set());

    // Clean up unused blob URLs (Garbage Collector)
    useEffect(() => {
        if (!isLoaded) return;

        // Current list of URLs actually in use
        const currentUrls = new Set(clips.map(c => c.url));

        // Find URLs that were previously used but are no longer in 'clips'
        usedUrlsRef.current.forEach(url => {
            if (!currentUrls.has(url) && url.startsWith('blob:')) {
                console.log('Garbage Collector: Revoking unused URL:', url);
                URL.revokeObjectURL(url);
            }
        });

        // Update tracking ref
        usedUrlsRef.current = currentUrls;
    }, [clips, isLoaded]);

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

    const addClip = (clip: Clip) => {
        setClips(prev => [...prev, clip]);
    };

    const updateClip = (id: string, updates: Partial<Clip>) => {
        setClips(prev => prev.map(c => c.id === id ? { ...c, ...updates } : c));
    };

    const deleteClip = (id: string) => {
        setClips(prev => prev.filter(c => c.id !== id));
    };

    const deleteAllClips = () => {
        setClips([]);
    };

    const clearStorage = async () => {
        await clearClipsFromIndexedDB();
    };

    return {
        clips,
        setClips,
        addClip,
        updateClip,
        deleteClip,
        deleteAllClips,
        isLoaded,
        clearStorage,
    };
}
