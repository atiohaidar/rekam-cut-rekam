import { openDB, DBSchema, IDBPDatabase } from 'idb';
import { Clip } from '@/types/editor';

interface ClipDB extends DBSchema {
    clips: {
        key: string;
        value: {
            id: string;
            startTime: number;
            duration: number;
            blob: Blob;
            timestamp: number;
        };
    };
}

const DB_NAME = 'video-editor-db';
const DB_VERSION = 1;
const STORE_NAME = 'clips';

let dbInstance: IDBPDatabase<ClipDB> | null = null;

async function getDB(): Promise<IDBPDatabase<ClipDB>> {
    if (dbInstance) return dbInstance;

    dbInstance = await openDB<ClipDB>(DB_NAME, DB_VERSION, {
        upgrade(db) {
            // Create object store if it doesn't exist
            if (!db.objectStoreNames.contains(STORE_NAME)) {
                db.createObjectStore(STORE_NAME, { keyPath: 'id' });
            }
        },
    });

    return dbInstance;
}

/**
 * Save clips to IndexedDB
 * Much faster than LocalStorage + Base64 conversion
 */
export async function saveClipsToIndexedDB(clips: Clip[]): Promise<void> {
    try {
        const db = await getDB();
        const tx = db.transaction(STORE_NAME, 'readwrite');
        const store = tx.objectStore(STORE_NAME);

        // Clear existing clips first
        await store.clear();

        // Save all clips
        const timestamp = Date.now();
        await Promise.all(
            clips.map(clip =>
                store.put({
                    id: clip.id,
                    startTime: clip.startTime,
                    duration: clip.duration,
                    blob: clip.blob,
                    timestamp,
                })
            )
        );

        await tx.done;
    } catch (error) {
        console.error('Failed to save clips to IndexedDB:', error);
        throw error;
    }
}

/**
 * Load clips from IndexedDB
 * Returns Clips with blob URLs ready to use
 */
export async function loadClipsFromIndexedDB(): Promise<Clip[]> {
    try {
        const db = await getDB();
        const allClips = await db.getAll(STORE_NAME);

        // Convert to Clip format with blob URLs
        const clips: Clip[] = allClips.map(stored => ({
            id: stored.id,
            startTime: stored.startTime,
            duration: stored.duration,
            blob: stored.blob,
            url: URL.createObjectURL(stored.blob),
        }));

        return clips;
    } catch (error) {
        console.error('Failed to load clips from IndexedDB:', error);
        return [];
    }
}

/**
 * Clear all clips from IndexedDB
 */
export async function clearClipsFromIndexedDB(): Promise<void> {
    try {
        const db = await getDB();
        await db.clear(STORE_NAME);
    } catch (error) {
        console.error('Failed to clear clips from IndexedDB:', error);
    }
}

/**
 * Get storage usage statistics
 */
export async function getStorageStats(): Promise<{
    clipCount: number;
    estimatedSize: number;
}> {
    try {
        const db = await getDB();
        const allClips = await db.getAll(STORE_NAME);

        const estimatedSize = allClips.reduce((total, clip) => {
            return total + clip.blob.size;
        }, 0);

        return {
            clipCount: allClips.length,
            estimatedSize,
        };
    } catch (error) {
        console.error('Failed to get storage stats:', error);
        return { clipCount: 0, estimatedSize: 0 };
    }
}

/**
 * Migrate from old LocalStorage to IndexedDB
 * Call this once to migrate existing data
 */
export async function migrateFromLocalStorage(): Promise<boolean> {
    try {
        const STORAGE_KEY = 'video-editor-clips';
        const stored = localStorage.getItem(STORAGE_KEY);

        if (!stored) return false;

        // Parse old format
        interface StoredClip {
            id: string;
            startTime: number;
            duration: number;
            blobBase64: string;
        }

        const storedClips: StoredClip[] = JSON.parse(stored);

        // Convert Base64 back to Blobs
        const clips: Clip[] = storedClips.map(stored => {
            const blob = base64ToBlob(stored.blobBase64, 'video/webm');
            return {
                id: stored.id,
                startTime: stored.startTime,
                duration: stored.duration,
                blob,
                url: URL.createObjectURL(blob),
            };
        });

        // Save to IndexedDB
        await saveClipsToIndexedDB(clips);

        // Clear old LocalStorage
        localStorage.removeItem(STORAGE_KEY);

        console.log(`Migrated ${clips.length} clips from LocalStorage to IndexedDB`);
        return true;
    } catch (error) {
        console.error('Failed to migrate from LocalStorage:', error);
        return false;
    }
}

function base64ToBlob(base64: string, type: string): Blob {
    const parts = base64.split(',');
    const byteString = atob(parts[1]);
    const ab = new ArrayBuffer(byteString.length);
    const ia = new Uint8Array(ab);
    for (let i = 0; i < byteString.length; i++) {
        ia[i] = byteString.charCodeAt(i);
    }
    return new Blob([ab], { type });
}
