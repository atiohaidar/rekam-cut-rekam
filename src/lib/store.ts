import type { Segment } from './timeline.ts';

/** Rekaman jadi. `peaks` = tinggi gelombang suara, PEAK_RATE titik per detik. */
export type Clip = {
  id: string;
  blob: Blob;
  /** Rentang yang gambar dan suaranya sama-sama ada. Di luar itu sambungan terasa tersendat. */
  start: number;
  end: number;
  /** Awal dan akhir bicara, kalau ketemu di dekat ujung rekaman. */
  voiceStart: number;
  voiceEnd: number;
  /** Diisi belakangan. Kosong berarti belum dihitung. */
  peaks: Float32Array;
  /** Video dari luar. Susunannya bisa apa saja, jadi selalu dikodekan ulang saat disimpan. */
  imported?: boolean;
};
export type Project = {
  history: Segment[][];
  /** Rekaman yang sedang berjalan. Dipakai untuk pemulihan kalau halaman mati. */
  pending: { clip: string; base: Segment[]; /** Bagian sesudah rekaman ini. */ rest?: Segment[] } | null;
};

let opening: Promise<IDBDatabase> | undefined;

function db() {
  return (opening ??= new Promise<IDBDatabase>((resolve, reject) => {
    const req = indexedDB.open('rekamcut', 1);
    req.onupgradeneeded = () => {
      req.result.createObjectStore('clips', { keyPath: 'id' });
      req.result.createObjectStore('chunks', { autoIncrement: true }).createIndex('clip', 'clip');
      req.result.createObjectStore('project');
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  }));
}

async function tx<T>(
  stores: string[],
  mode: IDBTransactionMode,
  run: (t: IDBTransaction) => IDBRequest<T> | void,
): Promise<T> {
  const t = (await db()).transaction(stores, mode);
  return new Promise<T>((resolve, reject) => {
    const req = run(t);
    t.oncomplete = () => resolve(req ? req.result : (undefined as T));
    t.onerror = t.onabort = () => reject(t.error);
  });
}

export const loadProject = () =>
  tx<Project | undefined>(['project'], 'readonly', (t) => t.objectStore('project').get('main'));

export const saveProject = (p: Project) =>
  tx(['project'], 'readwrite', (t) => t.objectStore('project').put(p, 'main'));

export const loadClips = () => tx<Clip[]>(['clips'], 'readonly', (t) => t.objectStore('clips').getAll());

export const deleteClips = (ids: string[]) =>
  tx<void>(['clips'], 'readwrite', (t) => ids.forEach((id) => t.objectStore('clips').delete(id)));

export const addChunk = (clip: string, data: Uint8Array) =>
  tx(['chunks'], 'readwrite', (t) => t.objectStore('chunks').add({ clip, data: new Blob([data as Uint8Array<ArrayBuffer>]) }));

export const putClip = (clip: Clip) => tx(['clips'], 'readwrite', (t) => t.objectStore('clips').put(clip));

export const loadChunks = async (clip: string) =>
  (await tx<{ data: Blob }[]>(['chunks'], 'readonly', (t) =>
    t.objectStore('chunks').index('clip').getAll(clip),
  )).map((c) => new Blob([c.data])); // Versi awal menyimpan bita mentah, bukan Blob.

/** Klip, garis waktu, dan penghapusan bahan mentahnya berhasil bersama atau gagal bersama. */
export const commitClip = (id: string, clip: Clip | null, project: Project) =>
  tx<void>(['clips', 'chunks', 'project'], 'readwrite', (t) => {
    if (clip) t.objectStore('clips').put(clip);
    const chunks = t.objectStore('chunks');
    const own = chunks.index('clip').getAllKeys(id);
    own.onsuccess = () => own.result.forEach((key) => chunks.delete(key));
    t.objectStore('project').put(project, 'main');
  });

/**
 * Perkiraan detik yang masih bisa direkam. `used` = ukuran video sekarang dalam bita.
 * Rekaman baru sempat tersimpan dua kali (saat disusun), dan hasil akhir butuh ruang seukuran videonya.
 * Browser tidak membuka sisa ruang disk yang sebenarnya, jadi ini batas atas.
 */
export async function secondsLeft(bytesPerSecond: number, used: number) {
  const e = await navigator.storage?.estimate?.().catch(() => null);
  if (!e?.quota) return null;
  return Math.max(0, (e.quota - (e.usage ?? 0) - used) / 2 / bytesPerSecond);
}

export const clearAll = () =>
  tx<void>(['clips', 'chunks', 'project'], 'readwrite', (t) => {
    for (const s of ['clips', 'chunks', 'project']) t.objectStore(s).clear();
  });
