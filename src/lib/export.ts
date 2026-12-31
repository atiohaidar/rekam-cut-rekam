import { AudioBufferSource, BufferTarget, CanvasSource, EncodedVideoPacketSource, Mp4OutputFormat, Output, Quality, StreamTarget } from 'mediabunny';
import { planCopy, writeCopy, type CopyPlan } from './copy.ts';
import { openClip, type OpenClip } from './media.ts';
import { pickCodecs } from './recorder.ts';
import type { Clip } from './store.ts';
import { length, total, type Segment } from './timeline.ts';

const RATE = 48000;
const FADE = 240; // 5 milidetik, supaya sambungan tidak berbunyi "tek".

const TEMP = 'simpan.mp4';

/** Berkas sementara di penyimpanan browser, supaya video panjang tidak menumpuk di memori. */
async function openTemp() {
  try {
    const dir = await navigator.storage.getDirectory();
    const file = await dir.getFileHandle(TEMP, { create: true });
    return { file, writable: await file.createWritable() };
  } catch {
    return null; // Browser lama: tampung di memori.
  }
}

export const clearTemp = () =>
  navigator.storage?.getDirectory?.().then((d) => d.removeEntry(TEMP)).catch(() => {});

/** Menggabungkan semua potongan jadi satu MP4. Gambar disalin kalau bisa, dikodekan ulang kalau tidak. */
export async function exportVideo(
  segs: Segment[],
  clips: Map<string, Clip>,
  onProgress: (n: number) => void,
  signal: AbortSignal,
): Promise<Blob> {
  // Susunan gambar video dari luar tidak tentu, jadi tidak disalin begitu saja.
  if (segs.some((s) => clips.get(s.clip)!.imported)) return write(segs, clips, onProgress, signal, null);
  try {
    const plan = await planCopy(segs, clips, signal);
    try {
      return await write(segs, clips, onProgress, signal, plan);
    } finally {
      plan.close();
    }
  } catch (e) {
    signal.throwIfAborted();
    if (e instanceof DOMException && e.name === 'QuotaExceededError') throw e;
    console.warn('Tidak bisa disalin, dikodekan ulang:', e);
    return write(segs, clips, onProgress, signal, null);
  }
}

async function write(
  segs: Segment[],
  clips: Map<string, Clip>,
  onProgress: (n: number) => void,
  signal: AbortSignal,
  plan: CopyPlan | null,
): Promise<Blob> {
  // Bingkainya ikut rekaman sendiri. Video dari luar yang bentuknya beda menyesuaikan.
  const main = segs.find((s) => !clips.get(s.clip)!.imported) ?? segs[0];
  const first = await openClip(clips.get(main.clip)!.blob);
  let size = { width: 1280, height: 720 };
  for await (const { canvas } of first.video.canvases()) {
    const shrink = Math.min(1, 1920 / Math.max(canvas.width, canvas.height));
    size = { width: Math.round(canvas.width * shrink) & ~1, height: Math.round(canvas.height * shrink) & ~1 };
    break;
  }
  first.close();

  const codecs = await pickCodecs(size.width, size.height);
  const canvas = Object.assign(document.createElement('canvas'), size);
  const g = canvas.getContext('2d', { alpha: false })!;
  const temp = await openTemp();
  const memory = new BufferTarget();
  const output = temp
    ? new Output({
        format: new Mp4OutputFormat({ fastStart: false }),
        target: new StreamTarget(temp.writable, { chunked: true }),
      })
    : new Output({ format: new Mp4OutputFormat(), target: memory });
  const copy = plan && new EncodedVideoPacketSource(plan.codec);
  const video = new CanvasSource(canvas, {
    codec: codecs.video,
    quality: new Quality({ bitrate: 6e6 }),
    keyFrameInterval: 2,
  });
  const audio = new AudioBufferSource({ codec: codecs.audio, quality: new Quality({ bitrate: 160e3 }) });
  output.addVideoTrack(copy ?? video);
  output.addAudioTrack(audio);

  const all = total(segs);
  let heard = 0; // Detik suara yang sudah ditulis.
  let failed = false;
  const pace = async (t: number) => {
    while (t > heard + 4 && !failed) await new Promise((r) => setTimeout(r, 4));
    signal.throwIfAborted();
    onProgress(t / all);
  };
  const opened = new Map<string, OpenClip>();
  try {
    await output.start();
    let start = 0;
    for (const [i, s] of segs.entries()) {
      let c = opened.get(s.clip);
      if (!c) opened.set(s.clip, (c = await openClip(clips.get(s.clip)!.blob, size)));
      await Promise.all([
        copy ? writeCopy(copy, plan!, i, pace, signal) : writeVideo(c, s, start),
        writeAudio(c, s, start).catch((e) => {
          failed = true;
          throw e;
        }),
      ]);
      start += length(s);
    }
    await output.finalize();
    return temp ? await temp.file.getFile() : new Blob([memory.buffer!], { type: 'video/mp4' });
  } catch (e) {
    await output.cancel().catch(() => {});
    throw e;
  } finally {
    for (const c of opened.values()) c.close();
  }

  async function writeVideo(c: OpenClip, s: Segment, start: number) {
    // Tiap gambar bertahan sampai gambar berikutnya, yang terakhir sampai ujung potongan.
    let shown = -1;
    for await (const f of c.video.canvases(s.in, s.out)) {
      signal.throwIfAborted();
      const at = shown < 0 ? start : start + f.timestamp - s.in;
      if (shown >= 0) await video.add(shown, at - shown);
      g.drawImage(f.canvas, 0, 0);
      shown = at;
      onProgress(at / all);
    }
    if (shown >= 0 && start + length(s) > shown) await video.add(shown, start + length(s) - shown);
  }

  async function writeAudio(c: OpenClip, s: Segment, start: number) {
    const begin = Math.round(start * RATE);
    const end = Math.round((start + length(s)) * RATE);
    let cursor = begin;

    const write = async (n: number, sample: (ch: number, i: number) => number) => {
      const out = new AudioBuffer({ length: n, numberOfChannels: 2, sampleRate: RATE });
      for (let ch = 0; ch < 2; ch++) {
        const d = out.getChannelData(ch);
        for (let i = 0; i < n; i++) {
          const edge = Math.min(cursor + i - begin, end - 1 - cursor - i);
          d[i] = sample(ch, i) * Math.min(1, edge / FADE);
        }
      }
      cursor += n;
      await audio.add(out);
      heard = cursor / RATE;
    };
    const silence = async (n: number) => {
      while (n > 0) {
        const part = Math.min(n, RATE);
        await write(part, () => 0);
        n -= part;
      }
    };

    if (c.audio) {
      for await (const { buffer, timestamp } of c.audio.buffers(s.in, s.out)) {
        signal.throwIfAborted();
        const at = begin + Math.round((timestamp - s.in) * RATE);
        const stop = Math.min(end, at + Math.round(buffer.duration * RATE));
        // Celah beberapa sampel hanya pembulatan, jadi tidak perlu diisi hening.
        if (at - cursor > 64) await silence(Math.min(at, end) - cursor);
        if (stop <= cursor) continue;
        const from = cursor - at;
        const step = buffer.sampleRate / RATE;
        const src = [0, 1].map((ch) => buffer.getChannelData(Math.min(ch, buffer.numberOfChannels - 1)));
        await write(stop - cursor, (ch, i) => {
          const p = Math.max(0, (from + i) * step);
          const k = Math.min(Math.floor(p), buffer.length - 1);
          const a = src[ch][k];
          return a + (src[ch][Math.min(k + 1, buffer.length - 1)] - a) * (p - k);
        });
      }
    }
    if (end > cursor) await silence(end - cursor);
  }
}
