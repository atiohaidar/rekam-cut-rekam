/** Memeriksa mikrofon: melihat keras suaranya, dan mendengar contohnya. Tidak ada yang disimpan. */
export class MicCheck {
  private source: MediaStreamAudioSourceNode;
  private meter: AnalyserNode;
  private data: Float32Array<ArrayBuffer>;
  private timer = 0;
  private shown = 0;
  private player: HTMLAudioElement | null = null;
  private recorder: MediaRecorder | null = null;
  private closed = false;

  constructor(ctx: AudioContext, private track: MediaStreamTrack, onLevel: (n: number) => void) {
    void ctx.resume();
    this.source = ctx.createMediaStreamSource(new MediaStream([track]));
    this.meter = ctx.createAnalyser();
    this.data = new Float32Array(this.meter.fftSize);
    this.source.connect(this.meter);
    this.timer = window.setInterval(() => {
      this.meter.getFloatTimeDomainData(this.data);
      let peak = 0;
      for (const n of this.data) peak = Math.max(peak, Math.abs(n));
      this.shown = Math.max(peak, this.shown * 0.8);
      onLevel(Math.min(1, Math.sqrt(this.shown)));
    }, 50);
  }

  /** Merekam beberapa detik lalu memutarnya. */
  async tryOut(seconds: number, onPlay: () => void) {
    const parts: Blob[] = [];
    const rec = (this.recorder = new MediaRecorder(new MediaStream([this.track])));
    rec.ondataavailable = (e) => parts.push(e.data);
    const stopped = new Promise((done, fail) => {
      rec.onstop = done;
      rec.onerror = fail;
    });
    rec.start();
    const timer = setTimeout(() => rec.state !== 'inactive' && rec.stop(), seconds * 1000);
    await stopped.finally(() => clearTimeout(timer));
    if (this.closed) return;
    onPlay();
    const url = URL.createObjectURL(new Blob(parts, { type: rec.mimeType }));
    const player = (this.player = new Audio(url));
    try {
      await new Promise<void>((done, fail) => {
        player.onended = player.onpause = () => done();
        player.onerror = () => fail(player.error);
        player.play().catch(fail);
      });
    } finally {
      URL.revokeObjectURL(url);
    }
  }

  close() {
    this.closed = true;
    clearInterval(this.timer);
    this.source.disconnect();
    if (this.recorder && this.recorder.state !== 'inactive') this.recorder.stop();
    this.player?.pause();
  }
}
