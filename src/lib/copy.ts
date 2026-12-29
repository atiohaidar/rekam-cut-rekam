import {
  BlobSource, BufferTarget, EncodedPacketSink, Input, MP4, Mp4OutputFormat, Output,
  VideoSampleSink, VideoSampleSource, type EncodedPacket, type VideoSample, type EncodedVideoPacketSource, type VideoCodec,
} from 'mediabunny';
import { videoSettings } from './recorder.ts';
import type { Clip } from './store.ts';
import { length, type Segment } from './timeline.ts';

/** Sederet gambar terkompresi yang disalin apa adanya. `shift` memindahkannya ke garis waktu hasil. */
type Piece = { sink: EncodedPacketSink; first: EncodedPacket; shift: number; start: number; end: number };
export type CopyPlan = { codec: VideoCodec; config: VideoDecoderConfig; pieces: Piece[][]; close(): void };

const MIN_EDGE = 0.017;

const bytes = (d: AllowSharedBufferSource | undefined) =>
  !d ? '' : (ArrayBuffer.isView(d) ? new Uint8Array(d.buffer, d.byteOffset, d.byteLength) : new Uint8Array(d)).join();

const fingerprint = (c: VideoDecoderConfig) =>
  [c.codec, c.codedWidth, c.codedHeight, bytes(c.description)].join('|');

/**
 * Menyiapkan penyalinan tanpa kode ulang. Video hanya bisa mulai diputar dari gambar kunci
 * (tiap detik ada satu), jadi yang dikodekan ulang cukup dari titik potong ke gambar kunci berikutnya.
 * Melempar galat kalau rekamannya tidak seragam, supaya pemanggil memakai cara penuh.
 */
export async function planCopy(segs: Segment[], clips: Map<string, Clip>, signal: AbortSignal): Promise<CopyPlan> {
  const inputs: Input[] = [];
  const close = () => inputs.forEach((i) => i.dispose());
  const opened = new Map<string, Awaited<ReturnType<typeof open>>>();
  let codec: VideoCodec | undefined;
  let config: VideoDecoderConfig | undefined;

  async function open(blob: Blob) {
    const input = new Input({ source: new BlobSource(blob), formats: [MP4] });
    inputs.push(input);
    const track = await input.getPrimaryVideoTrack();
    const own = await track?.getDecoderConfig();
    const kind = await track?.getCodec();
    if (!track || !own || !kind) throw new Error('Gambar tidak terbaca');
    config ??= own;
    codec ??= kind;
    if (kind !== codec || fingerprint(own) !== fingerprint(config)) throw new Error('Format rekaman berbeda');
    return { track, sink: new EncodedPacketSink(track) };
  }

  try {
    const pieces: Piece[][] = [];
    let start = 0;
    for (const s of segs) {
      signal.throwIfAborted();
      let c = opened.get(s.clip);
      if (!c) opened.set(s.clip, (c = await open(clips.get(s.clip)!.blob)));
      const end = start + length(s);
      const verify = { verifyKeyPackets: true };
      const list: Piece[] = [];

      let key = await c.sink.getKeyPacket(s.in, verify);
      if (!key || Math.abs(key.timestamp - s.in) > 0.001) {
        key = key ? await c.sink.getNextKeyPacket(key, verify) : await c.sink.getFirstKeyPacket(verify);
        const to = key && key.timestamp < s.out ? key.timestamp : s.out;
        // Lebih pendek dari satu gambar: cukup tampilkan gambar kuncinya sedikit lebih awal.
        if (!key || to === s.out || to - s.in > MIN_EDGE) {
          const edge = await open(await encodeEdge(c.track, codec!, s.in, to));
          const first = await edge.sink.getFirstPacket();
          if (!first) throw new Error('Sambungan kosong');
          list.push({ sink: edge.sink, first, shift: start, start, end: start + to - s.in });
        }
      }
      if (key && key.timestamp < s.out) {
        const at = start + Math.max(0, key.timestamp - s.in);
        list.push({ sink: c.sink, first: key, shift: at - key.timestamp, start: list.length ? at : start, end });
      }
      pieces.push(list);
      start = end;
    }
    return { codec: codec!, config: config!, pieces, close };
  } catch (e) {
    close();
    throw e;
  }

  async function encodeEdge(
    track: ConstructorParameters<typeof VideoSampleSink>[0], kind: VideoCodec, from: number, to: number,
  ) {
    const target = new BufferTarget();
    const output = new Output({ format: new Mp4OutputFormat(), target });
    // Pengaturan yang sama dengan perekam, supaya formatnya identik.
    const source = new VideoSampleSource(videoSettings(kind));
    output.addVideoTrack(source);
    await output.start();
    const sink = new VideoSampleSink(track);
    let count = 0;
    const put = async (sample: VideoSample) => {
      const at = Math.max(from, sample.timestamp);
      const until = Math.max(at + 0.001, Math.min(to, sample.timestamp + sample.duration));
      sample.setTimestamp(at - from);
      sample.setDuration(Math.max(0, until - at));
      await source.add(sample);
      sample.close();
      count++;
    };
    for await (const sample of sink.samples(from, to)) await put(sample);
    // Titik potong jatuh di celah antar gambar: tahan gambar sebelumnya.
    const before = count ? null : await sink.getSample(from);
    if (before) await put(before);
    await output.finalize();
    return new Blob([target.buffer!], { type: 'video/mp4' });
  }
}

/** Menulis satu potongan. `pace` menahan gambar supaya tidak jauh mendahului suara dan menumpuk di memori. */
export async function writeCopy(
  source: EncodedVideoPacketSource, plan: CopyPlan, index: number,
  pace: (t: number) => Promise<void>, signal: AbortSignal,
) {
  for (const p of plan.pieces[index]) {
    let held: EncodedPacket | null = null;
    let count = 0;
    const add = async (packet: EncodedPacket, until: number) => {
      await pace(packet.timestamp);
      await source.add(packet.clone({ duration: Math.max(0, until - packet.timestamp) }), { decoderConfig: plan.config });
    };
    for await (const raw of p.sink.packets(p.first)) {
      signal.throwIfAborted();
      const at = count++ ? raw.timestamp + p.shift : p.start;
      if (at >= p.end - 0.0005) break;
      const packet = raw.clone({ timestamp: at });
      if (held) await add(held, at);
      held = packet;
    }
    if (held) await add(held, p.end);
  }
}
