import { AudioBufferSink, BlobSource, CanvasSink, Input, MATROSKA, MP4, QTFF, WEBM, type InputAudioTrack } from 'mediabunny';
import type { Clip } from './store.ts';

export const PEAK_RATE = 20;

const open = (blob: Blob) => new Input({ source: new BlobSource(blob), formats: [MP4, QTFF, WEBM, MATROSKA] });

/** Pembaca klip. Dipakai bersama oleh pemutar dan penyimpan supaya hasilnya sama persis. */
export async function openClip(blob: Blob, size?: { width: number; height: number }) {
  const input = open(blob);
  const [v, a] = await Promise.all([input.getPrimaryVideoTrack(), input.getPrimaryAudioTrack()]);
  if (!v) throw new Error('Klip tanpa gambar');
  const sink = () => new CanvasSink(v, size ? { ...size, fit: 'contain', poolSize: 3 } : { poolSize: 3 });
  return {
    video: sink(),
    /** Pembaca terpisah, supaya potongan berikutnya bisa disiapkan selagi yang ini diputar. */
    frames: (from: number, to: number) => sink().canvases(from, to),
    audio: a && new AudioBufferSink(a),
    close: () => input.dispose(),
  };
}
export type OpenClip = Awaited<ReturnType<typeof openClip>>;

/** Mencari kapan bicara dimulai dan selesai, cukup dari detik-detik di kedua ujung. */
async function findVoice(track: InputAudioTrack, start: number, end: number) {
  const LOOK = 2;
  const STEP = 0.02;
  const KEEP = 0.12; // Sisakan sedikit napas supaya kata pertama dan terakhir tidak terpotong.
  const loudness = async (from: number, to: number) => {
    const sum = new Float64Array(Math.ceil((to - from) / STEP));
    const count = new Float64Array(sum.length);
    for await (const { buffer, timestamp } of new AudioBufferSink(track).buffers(from, to)) {
      const d = buffer.getChannelData(0);
      for (let i = 0; i < d.length; i++) {
        const k = Math.floor((timestamp + i / buffer.sampleRate - from) / STEP);
        if (k < 0 || k >= sum.length) continue;
        sum[k] += d[i] * d[i];
        count[k]++;
      }
    }
    return Array.from(sum, (n, k) => Math.sqrt(n / (count[k] || 1)));
  };
  const headTo = Math.min(end, start + LOOK);
  const tailFrom = Math.max(start, end - LOOK);
  const [head, tail] = await Promise.all([loudness(start, headTo), loudness(tailFrom, end)]);
  const loud = [...head, ...tail].sort((a, b) => a - b)[Math.floor((head.length + tail.length) * 0.9)];
  // Tidak ada yang bicara di sini, jadi heningnya mungkin disengaja.
  if (!(loud > 0.01)) return { voiceStart: start, voiceEnd: end };
  const speaks = (n: number) => n > loud * 0.12;
  const first = head.findIndex(speaks);
  const last = tail.findLastIndex(speaks);
  return {
    voiceStart: first < 0 ? start : Math.max(start, start + first * STEP - KEEP),
    voiceEnd: last < 0 ? end : Math.min(end, tailFrom + (last + 1) * STEP + KEEP),
  };
}

/** Hanya membaca keterangan dan kedua ujung, jadi cepat berapa pun panjang rekamannya. */
async function measure(blob: Blob) {
  const input = open(blob);
  try {
    const [video, track] = await Promise.all([input.getPrimaryVideoTrack(), input.getPrimaryAudioTrack()]);
    const tracks = [video, track].filter((t) => t !== null);
    const start = Math.max(0, ...(await Promise.all(tracks.map((t) => t.getFirstTimestamp()))));
    const end = Math.min(...(await Promise.all(tracks.map((t) => t.computeDuration()))));
    const voice = track && end > start ? await findVoice(track, start, end) : { voiceStart: start, voiceEnd: end };
    return { start, end, ...voice };
  } finally {
    input.dispose();
  }
}

/** Tinggi gelombang untuk seluruh klip. Lama untuk rekaman panjang, jadi jalan di belakang. */
export async function readPeaks(blob: Blob) {
  const input = open(blob);
  try {
    const track = await input.getPrimaryAudioTrack();
    const peaks = new Float32Array(Math.max(1, Math.ceil((await input.computeDuration()) * PEAK_RATE)));
    if (track) {
      for await (const { buffer, timestamp } of new AudioBufferSink(track).buffers()) {
        const data = buffer.getChannelData(0);
        for (let i = 0; i < data.length; i += 4) {
          const p = Math.floor((timestamp + i / buffer.sampleRate) * PEAK_RATE);
          const n = Math.abs(data[i]);
          if (n > peaks[p]) peaks[p] = n;
        }
      }
    }
    return peaks;
  } finally {
    input.dispose();
  }
}

/**
 * Menyusun klip dari pecahannya. Pecahan terakhir yang rusak (halaman mati) dilewati.
 * null berarti rekamannya memang terlalu pendek. Kegagalan lain dilempar supaya bahan mentahnya tidak dihapus.
 */
export async function buildClip(id: string, chunks: Blob[]): Promise<Clip | null> {
  let error: unknown;
  for (let n = chunks.length; n > 0 && n > chunks.length - 6; n--) {
    try {
      const blob = new Blob(chunks.slice(0, n), { type: 'video/mp4' });
      const at = await measure(blob);
      return at.end - at.start >= 0.2 ? { id, blob, ...at, peaks: new Float32Array() } : null;
    } catch (e) {
      error = e; // Coba lagi tanpa pecahan terakhir.
    }
  }
  const bytes = chunks.reduce((n, c) => n + c.size, 0);
  if (error && bytes > 100_000) throw error;
  return null;
}

/** Membaca video dari luar. null kalau browser ini tidak bisa membukanya. */
export async function importClip(id: string, file: Blob): Promise<Clip | null> {
  const input = open(file);
  try {
    const [v, a] = await Promise.all([input.getPrimaryVideoTrack(), input.getPrimaryAudioTrack()]);
    if (!v || !(await v.canDecode()) || (a && !(await a.canDecode()))) return null;
    const start = Math.max(0, await v.getFirstTimestamp());
    const end = await v.computeDuration();
    if (end - start < 0.2) return null;
    // Isinya sengaja tidak dirapikan, karena ujungnya dipilih sendiri oleh pemakai.
    return { id, blob: file, start, end, voiceStart: start, voiceEnd: end, peaks: new Float32Array(), imported: true };
  } catch (e) {
    console.info('Video tidak terbaca:', e);
    return null;
  } finally {
    input.dispose();
  }
}
