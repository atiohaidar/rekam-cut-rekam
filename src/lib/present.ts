import { arrange, crop, dragged, fit, HEIGHT, WIDTH, type Box, type Layout } from './layout.ts';

export const canPresent = () => !!navigator.mediaDevices && 'getDisplayMedia' in navigator.mediaDevices;

export const askScreen = () =>
  navigator.mediaDevices.getDisplayMedia({
    video: { width: { max: WIDTH }, height: { max: HEIGHT }, frameRate: { ideal: 30, max: 30 }, cursor: 'always' } as MediaTrackConstraints,
    audio: false,
    // Halaman ini sendiri tidak ditawarkan, supaya gambarnya tidak berulang ke dalam.
    selfBrowserSurface: 'exclude',
    surfaceSwitching: 'include',
  } as DisplayMediaStreamOptions);

/**
 * Gambar terbaru dari satu jalur. Di Chrome dan Edge dibaca langsung, karena elemen video
 * berhenti diperbarui saat halaman ini tertutup jendela presentasi.
 */
class Latest {
  private frame: VideoFrame | null = null;
  private video: HTMLVideoElement | null = null;
  private reader: ReadableStreamDefaultReader<VideoFrame> | null = null;
  private track: MediaStreamTrack;

  constructor(track: MediaStreamTrack) {
    // Disalin supaya menutup pembaca ini tidak mengganggu pratinjau.
    this.track = track.clone();
    if ('MediaStreamTrackProcessor' in window) {
      this.reader = new MediaStreamTrackProcessor({ track: this.track as MediaStreamVideoTrack }).readable.getReader();
      void this.pump(this.reader);
    } else {
      this.video = Object.assign(document.createElement('video'), { muted: true, playsInline: true, srcObject: new MediaStream([this.track]) });
      void this.video.play().catch(() => {});
    }
  }

  private async pump(reader: ReadableStreamDefaultReader<VideoFrame>) {
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) return;
        if (this.reader !== reader) return value.close();
        this.frame?.close();
        this.frame = value;
      }
    } catch (e) {
      console.info('Gambar berhenti:', e);
    }
  }

  get image(): { source: CanvasImageSource; w: number; h: number } | null {
    if (this.frame) return { source: this.frame, w: this.frame.displayWidth, h: this.frame.displayHeight };
    if (this.video?.videoWidth) return { source: this.video, w: this.video.videoWidth, h: this.video.videoHeight };
    return null;
  }

  close() {
    const reader = this.reader;
    this.reader = null;
    void reader?.cancel().catch(() => {});
    this.frame?.close();
    this.frame = null;
    if (this.video) this.video.srcObject = null;
    this.track.stop();
  }
}

/** Menggabungkan layar, muka, dan penunjuk jadi satu gambar, 30 kali per detik. */
export class Presenter {
  readonly canvas = Object.assign(document.createElement('canvas'), { width: WIDTH, height: HEIGHT });
  layout: Layout;
  /** Letak penunjuk di dalam bingkai. */
  pointer: { x: number; y: number } | null = null;
  /** Dipanggil tiap gambar selesai disusun. */
  onFrame: (() => void) | null = null;

  private g = this.canvas.getContext('2d', { alpha: false })!;
  private screen: Latest;
  private face: Latest | null = null;
  private clock: Worker;

  constructor(readonly stream: MediaStream, layout: Layout, onEnd: () => void) {
    this.layout = layout;
    const track = stream.getVideoTracks()[0];
    track.addEventListener('ended', onEnd);
    if ('contentHint' in track) track.contentHint = 'detail';
    this.screen = new Latest(track);
    // Waktu di halaman melambat jadi sekali per detik saat jendela lain dibuka. Di Worker tidak.
    const code = URL.createObjectURL(new Blob(['setInterval(() => postMessage(0), 1000 / 30)'], { type: 'text/javascript' }));
    this.clock = new Worker(code);
    URL.revokeObjectURL(code);
    this.clock.onmessage = () => {
      this.draw();
      this.onFrame?.();
    };
    this.draw();
  }

  setFace(track: MediaStreamTrack | null) {
    this.face?.close();
    this.face = track && new Latest(track);
  }

  close() {
    this.clock.terminate();
    this.onFrame = null;
    this.screen.close();
    this.face?.close();
    this.stream.getTracks().forEach((t) => t.stop());
  }

  private draw() {
    const { g } = this;
    const { screen, face } = arrange(this.layout);
    g.fillStyle = '#1c1d1b';
    g.fillRect(0, 0, WIDTH, HEIGHT);
    const s = this.screen.image;
    if (screen && s) {
      const b = fit(s.w, s.h, screen);
      g.drawImage(s.source, b.x, b.y, b.w, b.h);
    }
    const f = this.face?.image;
    if (face && f) this.drawFace(f, face);
    if (this.layout.pointer && this.pointer) this.drawPointer(this.pointer.x, this.pointer.y);
  }

  private drawFace(f: { source: CanvasImageSource; w: number; h: number }, box: Box) {
    const { g } = this;
    const c = crop(f.w, f.h, box);
    g.save();
    if (this.layout.place !== 'penuh') {
      g.beginPath();
      g.roundRect(box.x, box.y, box.w, box.h, this.layout.round ? box.h / 2 : 28);
      g.clip();
    }
    g.drawImage(f.source, c.x, c.y, c.w, c.h, box.x, box.y, box.w, box.h);
    g.restore();
    if (this.layout.place === 'penuh') return;
    g.beginPath();
    g.roundRect(box.x, box.y, box.w, box.h, this.layout.round ? box.h / 2 : 28);
    g.lineWidth = 6;
    g.strokeStyle = '#fcfcfa';
    g.stroke();
  }

  private drawPointer(x: number, y: number) {
    const { g } = this;
    for (const [r, color] of [[48, 'rgba(214, 62, 40, .3)'], [19, '#fcfcfa'], [15, '#d63e28']] as const) {
      g.beginPath();
      g.arc(x, y, r, 0, 2 * Math.PI);
      g.fillStyle = color;
      g.fill();
    }
  }
}

/** Menyeret muka, atau menunjuk slide kalau yang disentuh bukan muka. */
export const handle = (presenter: Presenter, onLayout: (l: Layout) => void) => (node: HTMLElement) => {
  let grab: { x: number; y: number } | null = null;
  const at = (e: PointerEvent) => {
    const r = presenter.canvas.getBoundingClientRect();
    return { x: ((e.clientX - r.left) / r.width) * WIDTH, y: ((e.clientY - r.top) / r.height) * HEIGHT };
  };
  const over = (q: { x: number; y: number }) => {
    const { face } = arrange(presenter.layout);
    return face && presenter.layout.place !== 'penuh' && q.x >= face.x && q.x <= face.x + face.w && q.y >= face.y && q.y <= face.y + face.h ? face : null;
  };
  const down = (e: PointerEvent) => {
    const q = at(e);
    const face = over(q);
    if (!face) return;
    grab = { x: q.x - face.x, y: q.y - face.y };
    presenter.pointer = null;
    node.setPointerCapture(e.pointerId);
  };
  const move = (e: PointerEvent) => {
    const q = at(e);
    if (grab) return onLayout(dragged(presenter.layout, q.x - grab.x, q.y - grab.y));
    const face = over(q);
    node.style.cursor = face ? 'grab' : presenter.layout.pointer ? 'none' : '';
    presenter.pointer = face ? null : q;
  };
  const up = () => (grab = null);
  const leave = () => (presenter.pointer = null);
  node.append(presenter.canvas);
  const all = { pointerdown: down, pointermove: move, pointerup: up, pointercancel: up, pointerleave: leave };
  for (const [k, f] of Object.entries(all)) node.addEventListener(k, f as EventListener);
  return () => {
    leave();
    for (const [k, f] of Object.entries(all)) node.removeEventListener(k, f as EventListener);
  };
};
