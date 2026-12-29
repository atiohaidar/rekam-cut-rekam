import { openClip, type OpenClip } from './media.ts';
import type { Clip } from './store.ts';
import { length, locate, slice, total, type Segment } from './timeline.ts';

const frame = () => new Promise<number>(requestAnimationFrame);

export class Player {
  onTime: (t: number) => void = () => {};
  onEnd: () => void = () => {};
  private open = new Map<string, Promise<OpenClip>>();
  private run = 0;
  private playing: AudioBufferSourceNode[] = [];
  private wanted: { segs: Segment[]; t: number } | null = null;
  private seeking = false;

  constructor(
    private clips: Map<string, Clip>,
    private ctx: AudioContext,
    private canvas: HTMLCanvasElement,
  ) {}

  private clip(id: string) {
    let c = this.open.get(id);
    if (!c) this.open.set(id, (c = openClip(this.clips.get(id)!.blob)));
    return c;
  }

  private draw(src: HTMLCanvasElement | OffscreenCanvas) {
    const c = this.canvas;
    if (c.width !== src.width || c.height !== src.height) {
      c.width = src.width;
      c.height = src.height;
    }
    c.getContext('2d')!.drawImage(src, 0, 0);
  }

  /** Menampilkan gambar di detik t. Saat digeser cepat, hanya posisi terakhir yang dikejar. */
  async seek(segs: Segment[], t: number) {
    this.stop();
    this.wanted = { segs, t };
    if (this.seeking) return;
    this.seeking = true;
    try {
      while (this.wanted) {
        const want: { segs: Segment[]; t: number } = this.wanted;
        this.wanted = null;
        const at = locate(want.segs, want.t);
        if (!at) continue;
        const { video } = await this.clip(want.segs[at.index].clip);
        let got = await video.getCanvas(at.src);
        if (!got) for await (const first of video.canvases(at.src)) { got = first; break; }
        if (got) this.draw(got.canvas);
      }
    } finally {
      this.seeking = false;
    }
  }

  async play(segs: Segment[], from: number) {
    this.stop();
    const run = this.run;
    const live = () => run === this.run;
    const rest = slice(segs, from, Infinity);
    const end = total(rest);
    await this.ctx.resume();
    // Klip pertama dibuka dulu supaya suara dan gambar mulai bersamaan.
    if (rest[0]) await this.clip(rest[0].clip);
    if (!live()) return;
    const base = this.ctx.currentTime + 0.12;
    const now = () => this.ctx.currentTime - base;

    const each = async (work: (s: Segment, start: number, c: OpenClip) => Promise<void>) => {
      let start = 0;
      for (const s of rest) {
        const c = await this.clip(s.clip);
        if (!live()) return;
        await work(s, start, c);
        start += length(s);
      }
    };

    // Gambar pertama potongan berikutnya didekode lebih dulu, supaya sambungannya tidak tersendat.
    const prepare = async (s: Segment | undefined) => {
      if (!s) return null;
      const frames = (await this.clip(s.clip)).frames(s.in, s.out);
      return { frames, first: await frames.next() };
    };
    const video = (async () => {
      let start = 0;
      let next = prepare(rest[0]);
      for (let i = 0; i < rest.length; i++) {
        const ready = (await next)!;
        next = prepare(rest[i + 1]);
        next.catch(() => {}); // Galatnya muncul saat ditunggu di putaran berikutnya.
        for (let f = ready.first; !f.done; f = await ready.frames.next()) {
          const at = start + Math.max(0, f.value.timestamp - rest[i].in);
          while (live() && now() < at) await frame();
          if (!live()) {
            void ready.frames.return();
            void next.then((n) => n?.frames.return(), () => {});
            return;
          }
          this.draw(f.value.canvas);
        }
        start += length(rest[i]);
      }
    })();

    const audio = each(async (s, start, c) => {
      if (!c.audio) return;
      for await (const { buffer, timestamp } of c.audio.buffers(s.in, s.out)) {
        while (live() && start + timestamp - s.in - now() > 1) await new Promise((r) => setTimeout(r, 100));
        if (!live()) return;
        const node = this.ctx.createBufferSource();
        node.buffer = buffer;
        node.connect(this.ctx.destination);
        const begin = Math.max(timestamp, s.in);
        const stop = Math.min(timestamp + buffer.duration, s.out);
        const late = Math.max(0, now() - (start + begin - s.in));
        if (stop - begin - late <= 0) continue;
        node.start(base + start + begin - s.in + late, begin - timestamp + late, stop - begin - late);
        this.playing.push(node);
        node.onended = () => this.playing.splice(this.playing.indexOf(node), 1);
      }
    });

    void (async () => {
      while (live() && now() < end) {
        this.onTime(from + Math.max(0, now()));
        await frame();
      }
      if (live()) {
        this.stop();
        this.onTime(total(segs));
        this.onEnd();
      }
    })();

    await Promise.all([video, audio]);
  }

  stop() {
    this.run++;
    for (const n of [...this.playing]) n.stop();
    this.playing = [];
  }

  async close() {
    this.stop();
    for (const c of this.open.values()) (await c.catch(() => null))?.close();
    this.open.clear();
  }
}
