<script lang="ts">
  import { onMount, tick } from 'svelte';
  import LayoutBar from './LayoutBar.svelte';
  import Strip from './Strip.svelte';
  import { clearTemp, exportVideo } from './lib/export.ts';
  import { START, type Layout } from './lib/layout.ts';
  import { buildClip, importClip, readPeaks } from './lib/media.ts';
  import { MicCheck } from './lib/mic.ts';
  import { Player } from './lib/player.ts';
  import { askScreen, canPresent, handle, Presenter } from './lib/present.ts';
  import { BYTES_PER_SECOND, record, Unsupported, type Recording } from './lib/recorder.ts';
  import * as store from './lib/store.ts';
  import { clock, keepAfter, keepBefore, remove, replace, total, type Segment } from './lib/timeline.ts';

  type Mode = 'memuat' | 'siap' | 'merekam' | 'jeda';
  let mode = $state<Mode>('memuat');
  let busy = $state(false);
  let error = $state('');
  /** Kabar baik di atas layar, dengan satu tindakan lanjutan. */
  let notice = $state.raw<{ text: string; undo?: boolean; share?: File; mic?: boolean } | null>(null);
  /** Yang sedang diisi rekaman ini, supaya jelas bagian mana yang aman. */
  let filling = $state('');
  let importing = $state(false);
  let view = $state.raw({ from: 0, span: 0 });
  let active = $state<'a' | 'b'>('a');
  let checking = $state(false);
  let level = $state(0);
  let trial = $state<'' | 'rekam' | 'putar' | 'gagal'>('');
  let stream = $state.raw<MediaStream | null>(null);
  let history = $state.raw<Segment[][]>([[]]);
  let head = $state(0);
  let mark = $state.raw<{ a: number; b: number } | null>(null);
  let playing = $state(false);
  let elapsed = $state(0);
  let base = $state(0);
  let quiet = $state(false);
  let devices = $state.raw<MediaDeviceInfo[]>([]);
  let camId = $state(localStorage.getItem('kamera') ?? '');
  let micId = $state(localStorage.getItem('mic') ?? '');
  let name = $state('');
  let progress = $state(0);
  let saving = $state(false);
  let waves = $state(0);
  let left = $state<number | null>(null);
  const minutes = $derived(left === null ? null : Math.floor(left / 60));

  /** Layar yang sedang dibagikan. Selama ada, yang direkam adalah gabungan layar dan muka. */
  let presenter = $state.raw<Presenter | null>(null);
  let layout = $state.raw<Layout>(savedLayout());
  let arranging = $state(false);
  let focused = $state(document.hasFocus());

  function savedLayout(): Layout {
    try {
      return { ...START, ...JSON.parse(localStorage.getItem('presentasi') ?? '{}') };
    } catch {
      return START;
    }
  }

  const clips = new Map<string, store.Clip>();
  const segs = $derived(history[history.length - 1]);
  const all = $derived(total(segs));
  const atEnd = $derived(all - head <= 0.05);

  let live = $state<HTMLVideoElement>()!;
  let shot = $state<HTMLCanvasElement>()!;
  let deviceDlg: HTMLDialogElement;
  let saveDlg: HTMLDialogElement;
  let newDlg: HTMLDialogElement;
  let fillDlg: HTMLDialogElement;
  let presentDlg: HTMLDialogElement;
  let picker: HTMLInputElement;
  let mic: MicCheck | null = null;
  let audio: AudioContext;
  let player: Player;
  let rec: Recording | null = null;
  let pending = $state.raw<store.Project['pending']>(null);
  let ticker = 0;
  let wake: WakeLockSentinel | null = null;
  let abort: AbortController | null = null;

  $effect(() => {
    if (live) live.srcObject = stream;
  });

  $effect(() => presenter?.setFace(stream?.getVideoTracks()[0] ?? null));

  function setLayout(l: Layout) {
    layout = l;
    if (presenter) presenter.layout = l;
    localStorage.setItem('presentasi', JSON.stringify(l));
  }

  /** Memilih layar, atau membuka pengaturannya kalau sudah dibagikan. */
  async function present() {
    if (busy) return;
    if (playing) toggle();
    if (!presenter) {
      let failed = '';
      await act(async () => {
        const s = await askScreen().catch((e) => {
          // Membatalkan pilihan layar bukan kesalahan.
          if (e.name !== 'NotAllowedError') failed = 'Layar tidak bisa dibagikan. Coba pilih jendela lain.';
          return null;
        });
        if (!s) return;
        const p: Presenter = new Presenter(s, layout, () => presenter === p && unshare('Layar berhenti dibagikan.'));
        presenter = p;
        if (!stream) await openCamera();
      });
      if (failed) error = failed;
      if (!presenter) return;
    }
    if (mode === 'jeda') {
      arranging = true;
      presentDlg.showModal();
    }
  }

  async function unshare(message = '') {
    const p = presenter;
    if (!p) return;
    presentDlg.close();
    if (mode === 'merekam') await halt(message + ' Rekaman sampai sini aman.');
    else if (message) notice = { text: message };
    presenter = null;
    p.close();
  }

  const NEAR = 15;
  const dtk = (t: number) => `${t.toFixed(1).replace('.', ',')} dtk`;

  /**
   * Menahan ketukan sesaat setelah susunan tombol berganti, supaya ketuk ganda tidak kena tombol
   * lain yang baru muncul di tempat yang sama.
   */
  let changed = 0;
  const settled = () => (changed = performance.now());
  $effect(() => {
    void mode;
    void !!mark;
    settled();
  });
  const calm = (work: () => unknown) => () => {
    if (performance.now() - changed > 400) void work();
  };

  class Unread extends Error {}

  function explain(e: unknown): string {
    if (e instanceof Unread) return 'Rekaman terakhir belum bisa dibuka, tapi belum hilang. Muat ulang halaman untuk mencoba lagi.';
    if (e instanceof Unsupported) return 'Browser ini belum bisa merekam. Pakai Chrome, Edge, atau Safari terbaru.';
    const n = e instanceof DOMException ? e.name : '';
    if (n === 'NotAllowedError') return 'Kamera dan mic belum diizinkan. Buka izin situs di browser, lalu coba lagi.';
    if (n === 'NotFoundError' || n === 'OverconstrainedError') return 'Kamera atau mic tidak ditemukan. Pasang dulu, lalu coba lagi.';
    if (n === 'NotReadableError') return 'Kamera sedang dipakai aplikasi lain. Tutup aplikasinya, lalu coba lagi.';
    if (n === 'QuotaExceededError') return 'Penyimpanan penuh. Kosongkan ruang, lalu coba lagi.';
    console.error(e);
    return 'Ada yang gagal. Coba lagi.';
  }

  /** Satu tindakan dalam satu waktu. Kegagalan selalu tampil di layar. */
  async function act(work: () => Promise<void>) {
    if (busy) return;
    busy = true;
    error = '';
    notice = null;
    try {
      await work();
    } catch (e) {
      error = explain(e);
    } finally {
      busy = false;
    }
  }

  const measureSpace = async () => {
    left = await store.secondsLeft(BYTES_PER_SECOND, all * BYTES_PER_SECOND);
  };
  $effect(() => {
    void mode;
    void history;
    void measureSpace();
    if (mode !== 'merekam') return;
    const timer = setInterval(measureSpace, 10_000);
    return () => clearInterval(timer);
  });

  const persist = (h: Segment[][]) => store.saveProject({ history: h, pending: null });

  onMount(() => {
    audio = new AudioContext();
    void act(async () => {
      if (!window.isSecureContext || !navigator.mediaDevices) throw new Unsupported();
      const saved = await store.loadProject();
      for (const c of await store.loadClips()) clips.set(c.id, c);
      if (saved) {
        history = saved.history;
        if (saved.pending) {
          pending = saved.pending;
          await finish();
        }
        const used = new Set(history.flat().map((s) => s.clip));
        const unused = [...clips.keys()].filter((id) => !used.has(id));
        if (unused.length) await store.deleteClips(unused);
        for (const id of unused) clips.delete(id);
      }
      void fillWaves();
      void clearTemp();
      if (history.length > 1) await pause();
      else {
        mode = 'siap';
        const ok = await navigator.permissions
          ?.query({ name: 'camera' as PermissionName })
          .then((p) => p.state === 'granted', () => false);
        if (ok) await openCamera();
      }
    }).then(() => {
      if (mode === 'memuat') void pause();
    });
    navigator.mediaDevices?.addEventListener('devicechange', listDevices);
    return () => {
      presenter?.close();
      stream?.getTracks().forEach((t) => t.stop());
    };
  });

  async function listDevices() {
    const before = devices.map((d) => d.deviceId);
    devices = (await navigator.mediaDevices.enumerateDevices()).filter((d) => d.deviceId);
    const fresh = devices.find((d) => d.kind === 'audioinput' && !['default', 'communications'].includes(d.deviceId) && !before.includes(d.deviceId));
    if (before.length && fresh?.label && !checking && (mode === 'siap' || mode === 'jeda')) notice = { text: `${fresh.label} terpasang.`, mic: true };
  }

  // Keras suara mic, selama lembar Kamera & mic terbuka.
  $effect(() => {
    if (!checking || !stream) return;
    trial = '';
    const check = (mic = new MicCheck(audio, stream.getAudioTracks()[0], (n) => (level = n)));
    return () => {
      check.close();
      if (mic === check) mic = null;
      level = 0;
    };
  });

  function openDevices() {
    notice = null;
    if (playing) toggle();
    checking = true;
    deviceDlg.showModal();
    if (!stream) void act(openCamera);
  }

  async function tryMic() {
    const check = mic;
    if (!check) return;
    trial = 'rekam';
    try {
      await check.tryOut(3, () => (trial = 'putar'));
      if (mic === check) trial = '';
    } catch (e) {
      console.info('Cek mic:', e);
      if (mic === check) trial = 'gagal';
    }
  }

  async function openCamera() {
    stream?.getTracks().forEach((t) => t.stop());
    stream = null;
    const want = (cam: string, mic: string) =>
      navigator.mediaDevices.getUserMedia({
        video: {
          ...(cam ? { deviceId: { exact: cam } } : { facingMode: 'user' }),
          width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 30, max: 30 },
        },
        audio: mic ? { deviceId: { exact: mic } } : true,
      });
    const s = await want(camId, micId).catch((e) => {
      // Perangkat pilihan terakhir sudah dicabut: pakai yang bawaan.
      if (e.name !== 'OverconstrainedError' && e.name !== 'NotFoundError') throw e;
      camId = micId = '';
      return want('', '');
    });
    for (const t of s.getTracks()) {
      t.addEventListener('ended', () => {
        if (stream !== s) return;
        stream = null;
        if (mode === 'merekam') void halt('Kamera atau mic terputus. Rekaman sampai sini aman.');
      });
    }
    stream = s;
    await listDevices();
  }

  /** Rentang yang akan diisi: bagian yang ditandai, atau titik posisi sekarang (tidak ada yang dibuang). */
  const target = () => mark ?? { a: head, b: head };

  /** Tanpa `into`, rekaman mengganti semua yang sesudah posisi sekarang. */
  const start = (into = { a: head, b: all }) =>
    act(async () => {
      player?.stop();
      playing = false;
      mark = null;
      void audio.resume();
      if (!stream) await openCamera();
      const kept = keepBefore(segs, into.a);
      const rest = keepAfter(segs, into.b);
      const clip = crypto.randomUUID();
      void navigator.storage?.persist?.();
      pending = { clip, base: kept, rest };
      await store.saveProject({ history, pending });
      rec = await record(stream!, clip, (e) => void halt(explain(e) + ' Rekaman sampai sini aman.'), presenter);
      base = total(kept);
      elapsed = 0;
      filling = into.b - into.a <= 0.05 ? (into.a >= all - 0.05 ? '' : 'Menyisipkan · bagian lain aman')
        : into.b >= all ? `Merekam ulang dari ${clock(into.a)}`
        : `Mengganti ${clock(into.a)}–${clock(into.b)}`;
      mode = 'merekam';
      watch();
      wake = (await navigator.wakeLock?.request('screen').catch(() => null)) ?? null;
    });

  /** Waktu berjalan dan pemeriksaan mic. */
  function watch() {
    const began = performance.now();
    const source = audio.createMediaStreamSource(stream!);
    const meter = audio.createAnalyser();
    const data = new Float32Array(meter.fftSize);
    source.connect(meter);
    let heard = began;
    ticker = window.setInterval(() => {
      const now = performance.now();
      elapsed = (now - began) / 1000;
      meter.getFloatTimeDomainData(data);
      if (audio.state !== 'running' || data.some((n) => Math.abs(n) > 0.003)) heard = now;
      quiet = now - heard > 4000;
      if (mode !== 'merekam') source.disconnect();
    }, 100);
  }

  /** Gelombang suara menyusul di belakang, satu per satu. */
  let drawing = false;
  async function fillWaves() {
    if (drawing) return;
    drawing = true;
    const failed = new Set<string>();
    try {
      for (;;) {
        const clip = [...clips.values()].find((c) => !c.peaks.length && !failed.has(c.id));
        if (!clip) break;
        try {
          clip.peaks = await readPeaks(clip.blob);
          waves++;
          if (clips.has(clip.id)) await store.putClip(clip);
        } catch (e) {
          failed.add(clip.id);
          console.error(e);
        }
      }
    } finally {
      drawing = false;
    }
  }

  /**
   * Menyambung rekaman baru. Hening sebelum mulai bicara dan sesudah selesai bicara dirapatkan,
   * tapi ujung yang dipilih sendiri oleh pengguna tidak diubah.
   */
  function join(kept: Segment[], clip: store.Clip, rest: Segment[]): Segment[] {
    const last = kept.at(-1);
    // Kalau ada yang menyusul, hening di ujung sisipan juga dirapatkan.
    const out = rest.length ? clip.voiceEnd : clip.end;
    if (!last) return [{ clip: clip.id, in: clip.start, out }, ...rest];
    const before = clips.get(last.clip);
    const natural = before && before.voiceEnd > last.in + 0.1 && Math.abs(last.out - before.end) < 0.06;
    return [
      ...kept.slice(0, -1),
      natural ? { ...last, out: Math.min(last.out, before.voiceEnd) } : last,
      { clip: clip.id, in: clip.voiceStart, out },
      ...rest,
    ];
  }

  /** Menutup rekaman, juga dipakai saat memulihkan rekaman yang terputus. */
  async function finish() {
    clearInterval(ticker);
    quiet = false;
    void wake?.release();
    wake = null;
    const r = rec;
    const p = pending;
    rec = null;
    pending = null;
    if (!p) return;
    let failed: unknown;
    await r?.stop().catch((e) => (failed = e));
    const clip = await buildClip(p.clip, await store.loadChunks(p.clip)).catch((e) => {
      console.error(e);
      throw new Unread();
    });
    const next = clip
      ? [...history, join(p.base, clip, p.rest ?? [])]
      : history;
    await store.commitClip(p.clip, clip, { history: next, pending: null });
    if (clip) clips.set(clip.id, clip);
    history = next;
    void fillWaves();
    if (failed) throw failed;
  }

  async function pause(at = Infinity) {
    head = Math.min(at, total(history[history.length - 1]));
    mode = history.length > 1 ? 'jeda' : 'siap';
    await tick();
    // Gambar menyusul. Tombol tidak perlu menunggunya.
    if (mode === 'jeda') show().catch((e) => (error = explain(e)));
  }

  async function halt(message = '') {
    // Kegagalan bisa datang saat tindakan lain belum selesai. Jangan sampai terlewat.
    while (busy) await new Promise((r) => setTimeout(r, 50));
    if (mode !== 'merekam') return;
    const rest = total(pending?.rest ?? []);
    const dropped = all - total(pending?.base ?? []) - rest;
    const steps = history.length;
    await act(async () => {
      try {
        await finish();
      } finally {
        mark = null;
        // Sesudah menyisipkan, posisinya di ujung sisipan, bukan di ujung video.
        await pause(total(history[history.length - 1]) - rest);
      }
    });
    if (message) error = message;
    // Kurang dari sedetik biasanya cuma ujung yang dirapikan.
    else if (!error && dropped > 1 && history.length > steps) notice = { text: `${dtk(dropped)} yang lama diganti.`, undo: true };
  }

  async function show() {
    player ??= new Player(clips, audio, shot);
    player.onTime = (t) => (head = t);
    player.onEnd = () => (playing = false);
    await player.seek(segs, head);
  }

  function seek(t: number) {
    playing = false;
    if (notice?.undo) notice = null;
    head = t;
    player.seek(segs, t).catch((e) => (error = explain(e)));
  }

  function toggle() {
    if (playing) {
      player.stop();
      playing = false;
      return;
    }
    playing = true;
    const from = mark ? mark.a : atEnd ? 0 : head;
    player.play(segs, from).catch((e) => {
      playing = false;
      error = explain(e);
    });
  }

  function startMark() {
    const a = Math.min(head, Math.max(0, all - 3));
    mark = { a, b: Math.min(all, a + 3) };
    active = 'a';
    near(a + 1.5);
    seek(a);
  }

  /** Memperbesar garis waktu di sekitar detik t. */
  function near(t: number) {
    if (all > NEAR) view = { from: Math.min(all - NEAR, Math.max(0, t - NEAR / 2)), span: NEAR };
  }

  /** Menggeser posisi atau batas yang aktif sedikit demi sedikit. */
  function nudge(by: number) {
    const at = mark ? mark[active] : head;
    if (!view.span) near(at);
    if (!mark) return seek(Math.min(all, Math.max(0, head + by)));
    setMark(active === 'a'
      ? { a: Math.min(mark.b - 0.1, Math.max(0, mark.a + by)), b: mark.b }
      : { a: mark.a, b: Math.max(mark.a + 0.1, Math.min(all, mark.b + by)) });
  }

  function setMark(m: { a: number; b: number }) {
    // Gambar mengikuti batas yang digeser.
    seek(m.a === mark?.a ? Math.max(m.a, m.b - 0.05) : m.a);
    mark = m;
  }

  /** Ditahan berarti terus, makin lama makin cepat. */
  let holding = 0;
  function hold(e: PointerEvent, by: number) {
    if (e.button) return;
    let n = 0;
    const step = () => {
      nudge(n++ < 15 ? by : by * 5);
      holding = window.setTimeout(step, n === 1 ? 450 : 90);
    };
    clearTimeout(holding);
    step();
  }
  const release = () => clearTimeout(holding);

  async function pick(e: Event & { currentTarget: HTMLInputElement }) {
    const file = e.currentTarget.files?.[0];
    e.currentTarget.value = '';
    if (!file) return;
    const into = target();
    let after: typeof notice = null;
    let failed = '';
    importing = true;
    await act(async () => {
      player?.stop();
      playing = false;
      const room = await navigator.storage?.estimate?.().catch(() => null);
      if (room?.quota && file.size + 5e7 > room.quota - (room.usage ?? 0)) return void (failed = 'Ruang tidak cukup untuk video ini.');
      const clip = await importClip(crypto.randomUUID(), file);
      if (!clip) return void (failed = 'Video ini tidak bisa dibuka di browser ini.');
      const fresh = { clip: clip.id, in: clip.start, out: clip.end };
      const next = [...history, replace(segs, into.a, into.b, fresh)];
      await store.commitClip(clip.id, clip, { history: next, pending: null });
      clips.set(clip.id, clip);
      history = next;
      mark = null;
      void fillWaves();
      if (into.b > into.a) after = { text: `${dtk(into.b - into.a)} yang lama diganti.`, undo: true };
      await pause(into.a + clip.end - clip.start);
    });
    importing = false;
    if (failed) error = failed;
    else if (after) notice = after;
  }

  const cut = async () => {
    const gone = mark!.b - mark!.a;
    await dropMark();
    if (!error) notice = { text: `Dibuang ${dtk(gone)}.`, undo: true };
  };
  const dropMark = () =>
    act(async () => {
      const next = [...history, remove(segs, mark!.a, mark!.b)];
      await persist(next);
      const at = mark!.a;
      history = next;
      mark = null;
      head = Math.min(at, total(next[next.length - 1]));
      if (total(segs) === 0) mode = 'siap';
      else seek(head);
    });

  const undo = () =>
    act(async () => {
      if (history.length < 2) return;
      const next = history.slice(0, -1);
      await persist(next);
      player?.stop();
      playing = false;
      mark = null;
      history = next;
      if (total(segs) === 0) {
        head = 0;
        mode = 'siap';
        if (!stream) await openCamera();
      } else await pause(head);
    });

  const reset = () =>
    act(async () => {
      newDlg.close();
      playing = false;
      await player?.close();
      player = undefined!;
      await store.clearAll();
      clips.clear();
      history = [[]];
      head = 0;
      mark = null;
      name = '';
      mode = 'siap';
      if (!stream) await openCamera();
    });

  async function save(e: SubmitEvent) {
    e.preventDefault();
    saving = true;
    progress = 0;
    error = '';
    notice = null;
    abort = new AbortController();
    try {
      const blob = await exportVideo(segs, clips, (n) => (progress = n), abort.signal);
      const url = URL.createObjectURL(blob);
      const file = name.trim().replace(/[\\/:*?"<>|\x00-\x1f]/g, '-').slice(0, 80) || 'Rekaman';
      Object.assign(document.createElement('a'), { href: url, download: `${file}.mp4` }).click();
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
      saveDlg.close();
      const share = new File([blob], `${file}.mp4`, { type: 'video/mp4' });
      notice = { text: 'Tersimpan di unduhan.', share: navigator.canShare?.({ files: [share] }) ? share : undefined };
    } catch (err) {
      if (!abort.signal.aborted) {
        saveDlg.close();
        error = `Video gagal disimpan. Rekamanmu tetap aman, coba lagi. ${err instanceof Unsupported ? explain(err) : ''}`;
        console.error(err);
      }
    } finally {
      saving = false;
    }
  }

  const shareFile = (file: File) =>
    navigator.share({ files: [file] }).catch((e) => {
      if (e.name !== 'AbortError') error = 'Tidak bisa dibagikan. Ambil videonya dari unduhan.';
    });

  function changeDevice() {
    localStorage.setItem('kamera', camId);
    localStorage.setItem('mic', micId);
    void act(openCamera);
  }

  function keys(e: KeyboardEvent) {
    if (e.defaultPrevented || busy || document.querySelector('dialog[open]')) return;
    // Tombol yang dipilih lewat papan ketik tetap ditekan dengan Spasi seperti biasa.
    const onButton = e.target instanceof HTMLButtonElement;
    const key = e.key.toLowerCase();
    const arrow = { arrowleft: -1, arrowright: 1 }[key];
    if ((e.ctrlKey || e.metaKey) && key === 'z') {
      if (mode === 'jeda') void undo();
    } else if (e.ctrlKey || e.metaKey || e.altKey) return;
    else if (key === 'r' || (key === ' ' && !onButton)) {
      if (e.repeat) return e.preventDefault();
      calm(() => {
        if (mode === 'merekam') void halt();
        else if (mode === 'siap') stream && void start();
        else if (mode === 'jeda' && key === ' ') toggle();
        else if (mode === 'jeda' && !mark) void start();
      })();
    } else if (arrow && mode === 'jeda') {
      const by = arrow * (e.shiftKey ? 0.1 : 1);
      if (mark) nudge(by);
      else seek(Math.min(all, Math.max(0, head + by)));
    }
    else if (e.key === 'Escape' && mark) mark = null;
    else return;
    e.preventDefault();
  }
</script>

<svelte:window
  onclickcapture={(e) => e.detail > 0 && (e.target as Element).closest?.('button')?.blur()}
  onfocus={() => (focused = true)}
  onblur={() => (focused = false)}
  onkeydown={keys}
  onbeforeunload={(e) => (mode === 'merekam' || saving) && e.preventDefault()}
/>

<svelte:head><title>{mode === 'merekam' ? `● ${clock(base + elapsed)} RekamCut` : 'RekamCut'}</title></svelte:head>

<main class={{ night: mode === 'merekam' }}>
  {#if mode !== 'merekam'}
    <header>
      <!-- Baru dan Simpan sengaja berjauhan, karena yang satu menghapus. -->
      {#if mode === 'jeda'}<button disabled={busy} onclick={() => newDlg.showModal()}>Baru</button>{/if}
      <span class={['brand', { mid: mode === 'jeda' }]}>
        {#if mode === 'jeda'}<span class="mono total">Total {clock(all)}</span>{:else}<span class="logo">RekamCut</span>{/if}
        {#if minutes !== null && mode !== 'memuat'}
          <span class={['left', { low: minutes < 10 }]}>Sisa ±{minutes} menit</span>
        {/if}
      </span>
      {#if mode === 'jeda'}
        <span class="group">
          {#if canPresent()}
            <button class="icon" disabled={busy || !!mark} aria-pressed={!!presenter} aria-label="Presentasi" title="Presentasi: rekam layar dan muka" onclick={present}>{@render screenIcon()}</button>
          {/if}
          <button class="icon" disabled={busy} aria-label="Kamera & mic" title="Kamera & mic" onclick={openDevices}>
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3.5a2.8 2.8 0 00-2.8 2.8v4.9a2.8 2.8 0 005.6 0V6.3A2.8 2.8 0 0012 3.5M6 11a6 6 0 0012 0M12 17v3.5M9 20.5h6" /></svg>
          </button>
          <button disabled={busy || !!mark} onclick={() => { player.stop(); playing = false; saveDlg.showModal(); }}>Simpan</button>
        </span>
      {:else if stream}
        <span class="group">
          {#if presenter}<button disabled={busy} onclick={() => unshare()}>Berhenti berbagi</button>
          {:else if canPresent()}<button disabled={busy} onclick={present}>{@render screenIcon()}Presentasi</button>{/if}
          <button onclick={openDevices}>Kamera &amp; mic</button>
        </span>
      {/if}
    </header>
  {/if}

  {#if error}<p class="error" role="alert">{error}</p>{/if}
  {#if notice}
    <div class="notice" role="status">
      <span>{notice.text}</span>
      {#if notice.undo}<button onclick={undo}>Urungkan</button>{/if}
      {#if notice.mic}<button onclick={openDevices}>Cek suara</button>{/if}
      {#if notice.share}<button onclick={() => shareFile(notice!.share!)}>Bagikan</button>{/if}
      <button aria-label="Tutup pesan" onclick={() => (notice = null)}>
        <svg width="14" height="14" viewBox="0 0 14 14" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d="M2 2l10 10M12 2L2 12" /></svg>
      </button>
    </div>
  {/if}

  <div class="stage">
    <!-- svelte-ignore a11y_media_has_caption -->
    <video bind:this={live} class={{ off: mode === 'jeda' || !stream || !!presenter }} autoplay muted playsinline aria-label="Pratinjau kamera"></video>
    <canvas bind:this={shot} class={{ off: mode !== 'jeda' }} width="1280" height="720"></canvas>
    {#if presenter && mode !== 'jeda'}<div class="present" role="img" aria-label="Pratinjau presentasi. Seret muka untuk memindahkannya" {@attach handle(presenter, setLayout)}></div>{/if}
    {#if mode === 'merekam'}
      <div class="pill"><i></i>Merekam <span class="mono">{clock(base + elapsed)}</span></div>
      {#if filling}<div class="pill what">{filling}</div>{/if}
      {#if quiet}<div class="pill warn" role="alert">Mic tidak terdengar</div>
      {:else if minutes !== null && minutes < 5}<div class="pill warn" role="alert">Ruang tinggal ±{minutes} menit</div>{/if}
    {:else if mode === 'jeda'}
      <button class={['play', { playing }]} aria-label={playing ? 'Berhenti' : 'Putar'} onclick={toggle}>
        <svg width="18" height="20" aria-hidden="true"><path d={playing ? 'M2 2h5v16H2zM11 2h5v16h-5z' : 'M3 2l14 8-14 8z'} fill="currentColor" /></svg>
      </button>
    {/if}
  </div>

  {#if presenter && mode !== 'jeda'}<LayoutBar {layout} onchange={setLayout} />{/if}
  {#if mode === 'merekam'}
    <div class="bar" aria-hidden="true">
      {#if base > 0}<i style:flex-grow={base}></i>{/if}<i class="on" style:flex-grow={elapsed}></i>
      {#if pending?.rest?.length}<i style:flex-grow={total(pending.rest)}></i>{:else}<i class="rest" style:flex-grow={Math.max(10, (base + elapsed) * 0.25)}></i>{/if}
    </div>
  {:else if mode === 'jeda'}
    <div class="strip">
      <div class="time">
        {@render step(-0.1, 'Mundur sedikit', 'M14.5 6L8.5 12L14.5 18')}
        <div class="at">
          {#if mark}
            <span class="mono">{clock(mark.a, true)} – {clock(mark.b, true)}</span><b class="hot">{active === 'a' ? 'Geser awal' : 'Geser akhir'}</b>
          {:else}
            <span class="mono">{clock(head, true)}</span>{#if atEnd}<b>Geser garis untuk mengubah</b>{/if}
          {/if}
        </div>
        {@render step(0.1, 'Maju sedikit', 'M9.5 6L15.5 12L9.5 18')}
        {#if all > NEAR}
          <button class="icon" aria-label={view.span ? 'Lihat semua' : 'Perbesar garis waktu'} onclick={() => (view.span ? (view = { from: 0, span: 0 }) : near(mark ? mark[active] : head))}>
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d={`M10.5 4a6.5 6.5 0 100 13 6.5 6.5 0 000-13M15.3 15.3L20 20M7.5 10.5h6${view.span ? '' : 'M10.5 7.5v6'}`} /></svg>
          </button>
        {/if}
      </div>
      <Strip {waves} {segs} {clips} {head} {mark} bind:view bind:active onhead={seek} onmark={setMark} />
      <div class="edit">
        {#if mark}
          <button onclick={calm(() => (mark = null))}>Batal</button>
          <button disabled={busy} onclick={calm(() => fillDlg.showModal())}>Ganti</button>
        {:else}
          <button disabled={busy || history.length < 2} onclick={calm(undo)}>Urungkan</button>
          <button disabled={busy} onclick={calm(() => fillDlg.showModal())}>Sisipkan</button>
          <button disabled={busy} onclick={calm(startMark)}>Potong</button>
        {/if}
      </div>
    </div>
  {/if}

  <footer>
    {#if mode === 'merekam'}
      <button class="main" disabled={busy} onclick={calm(() => halt())}>
        <svg width="12" height="14" aria-hidden="true"><path d="M1 1h3.5v12H1zM7.5 1H11v12H7.5z" fill="currentColor" /></svg>{busy ? 'Menyiapkan…' : 'Jeda'}
      </button>
    {:else if mode === 'jeda' && mark}
      <button class="danger wideBtn" disabled={busy} onclick={calm(cut)}>Buang {dtk(mark.b - mark.a)}</button>
    {:else if mode === 'jeda'}
      <button class="main wideBtn" disabled={busy} onclick={calm(() => start())}><i class="dot"></i>{importing ? 'Mengambil video…' : atEnd ? 'Lanjut' : `Rekam ulang dari ${clock(head)}`}</button>
    {:else if mode === 'siap'}
      <button disabled={busy} onclick={() => picker.click()}>{importing ? 'Mengambil video…' : 'Ambil video'}</button>
      {#if stream}
        <button class="main" disabled={busy} onclick={() => start()}><i class="dot"></i>Rekam</button>
      {:else}
        <button class="main" disabled={busy} onclick={() => act(openCamera)}>Nyalakan kamera</button>
      {/if}
    {/if}
  </footer>
  {#if mode === 'merekam' || mode === 'jeda' || (mode === 'siap' && stream)}
    <p class={['hint', { away: !focused }]}>
      {#if !focused}Klik jendela ini dulu supaya pintasannya jalan.
      {:else if mode === 'merekam'}<kbd>Spasi</kbd> jeda
      {:else if mode === 'siap'}<kbd>Spasi</kbd> mulai merekam
      {:else if mark}<kbd>←</kbd><kbd>→</kbd> geser batas <kbd>Spasi</kbd> putar <kbd>Esc</kbd> batal
      {:else}<kbd>←</kbd><kbd>→</kbd> mundur dan maju 1 detik <kbd>Spasi</kbd> putar <kbd>R</kbd> rekam dari sini{/if}
    </p>
  {/if}
</main>

{#snippet screenIcon()}
  <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3.5 5h17v11.5h-17zM9 20h6M12 16.5V20M10.3 8.3l4 2.5-4 2.5z" /></svg>
{/snippet}

{#snippet step(by: number, name: string, d: string)}
  <button
    class="icon" aria-label={name} onpointerdown={(e) => hold(e, by)} onpointerup={release} onpointerleave={release} onpointercancel={release}
    oncontextmenu={(e) => e.preventDefault()} onclick={(e) => e.detail === 0 && nudge(by)}
  >
    <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path {d} /></svg>
  </button>
{/snippet}

<input bind:this={picker} class="picker" type="file" accept="video/*" aria-label="Video dari perangkat" tabindex="-1" onchange={pick} />

<dialog bind:this={fillDlg} aria-labelledby="d4" onclose={settled}>
  <div class="stack">
    <h2 id="d4">{mark ? 'Ganti bagian ini' : atEnd ? 'Tambah di akhir' : `Sisipkan di ${clock(head)}`}</h2>
    <p>
      {#if mark}{clock(mark.a, true)} – {clock(mark.b, true)} diganti, gambar dan suaranya. Penggantinya boleh lebih panjang atau pendek.
      {:else}Tidak ada yang dibuang.{/if}
    </p>
    <button class="main" onclick={() => { fillDlg.close(); void start(target()); }}><i class="dot"></i>Rekam sekarang</button>
    <button onclick={() => { fillDlg.close(); picker.click(); }}>Ambil dari perangkat</button>
    <button onclick={() => fillDlg.close()}>Batal</button>
  </div>
</dialog>

<dialog bind:this={deviceDlg} aria-labelledby="d1" onclose={() => { checking = false; settled(); }}>
  <div class="stack">
    <h2 id="d1">Kamera &amp; mic</h2>
    {#each [['videoinput', 'Kamera'], ['audioinput', 'Mic']] as [kind, title] (kind)}
      <label>{title}
        <select
          value={kind === 'videoinput' ? camId : micId}
          onchange={(e) => { if (kind === 'videoinput') camId = e.currentTarget.value; else micId = e.currentTarget.value; changeDevice(); }}
        >
          <option value="">Bawaan</option>
          {#each devices.filter((d) => d.kind === kind && d.deviceId !== 'default') as d (d.deviceId)}
            <option value={d.deviceId}>{d.label || title}</option>
          {/each}
        </select>
      </label>
    {/each}
    <div class="meter" role="meter" aria-label="Keras suara mic" aria-valuemin="0" aria-valuemax="1" aria-valuenow={level}><i style:width={`${level * 100}%`}></i></div>
    <p aria-live="polite">
      {trial === 'gagal' ? 'Mic ini tidak bisa dicek. Pilih yang lain.' : trial === 'rekam' ? 'Bicara sekarang…' : trial === 'putar' ? 'Ini suaramu.' : 'Coba bicara. Garisnya harus bergerak.'}
    </p>
    <div class="actions">
      <button disabled={!stream || busy || trial === 'rekam' || trial === 'putar'} onclick={tryMic}>Rekam 3 detik</button>
      <button class="main" onclick={() => deviceDlg.close()}>Selesai</button>
    </div>
  </div>
</dialog>

<dialog bind:this={presentDlg} class="wide" aria-labelledby="d5" onclose={() => { arranging = false; settled(); }}>
  <div class="stack">
    <h2 id="d5">Presentasi</h2>
    {#if presenter && arranging}
      <div class="present inside" role="img" aria-label="Pratinjau presentasi. Seret muka untuk memindahkannya" {@attach handle(presenter, setLayout)}></div>
      <LayoutBar {layout} onchange={setLayout} />
    {/if}
    <p>Rekaman berikutnya berisi layar dan mukamu.</p>
    <div class="actions">
      <button onclick={() => unshare()}>Berhenti berbagi</button>
      <button class="main" onclick={() => presentDlg.close()}>Selesai</button>
    </div>
  </div>
</dialog>

<dialog bind:this={saveDlg} aria-labelledby="d2" onclose={() => { abort?.abort(); settled(); }}>
  <form onsubmit={save}>
    <h2 id="d2">Simpan video</h2>
    {#if saving}
      <progress max="1" value={progress} aria-label="Menyimpan"></progress>
      <span class="mono">{Math.round(progress * 100)}%</span>
    {:else}
      <label>Nama (boleh kosong)<input bind:value={name} placeholder="Rekaman" maxlength="80" autocomplete="off" /></label>
      <span>Seluruh video, {clock(all)}, masuk ke unduhan.</span>
    {/if}
    <div class="actions">
      <button type="button" onclick={() => saveDlg.close()}>Batal</button>
      {#if !saving}<button class="main">Simpan</button>{/if}
    </div>
  </form>
</dialog>

<dialog bind:this={newDlg} aria-labelledby="d3">
  <div class="stack">
    <h2 id="d3">Mulai video baru?</h2>
    <p>Rekaman ini dihapus dan tidak bisa dikembalikan.</p>
    <div class="actions">
      <button onclick={() => newDlg.close()}>Batal</button>
      <button class="danger" onclick={reset}>Hapus</button>
    </div>
  </div>
</dialog>

<style>
  main { height: 100dvh; display: flex; flex-direction: column; padding: 0 24px env(safe-area-inset-bottom); background: var(--bg); color: var(--body); }
  header { flex: none; height: 64px; display: flex; align-items: center; justify-content: space-between; }
  .group { display: flex; gap: 8px; }
  .logo { font: 800 18px var(--display); color: var(--text); }
  .brand { display: flex; align-items: baseline; gap: 12px; }
  .left { font: 500 13px var(--mono); color: var(--muted); }
  .low { padding: 2px 8px; border-radius: 6px; background: var(--warn-bg); color: var(--warn-ink); }
  .error { flex: none; margin: 0 auto 12px; padding: 10px 14px; border-radius: 10px; background: var(--rec-bg); color: var(--rec-ink); }
  .notice { flex: none; display: flex; align-items: center; gap: 4px; margin: 0 auto 12px; padding-left: 14px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); color: var(--text); }
  .notice span { flex: 1; }
  .notice button { border: 0; background: none; padding: 0 12px; }
  .mid { flex: 1; justify-content: center; }
  .total { color: var(--text); }
  .icon { width: 44px; padding: 0; }
  .time { display: flex; align-items: center; gap: 8px; width: min(100%, 460px); margin: 0 auto; }
  .time .icon { touch-action: none; }
  .at { flex: 1; min-height: 44px; display: flex; flex-direction: column; align-items: center; justify-content: center; color: var(--text); line-height: 1.4; }
  .at b { font: 700 13px/1.4 var(--display); color: var(--muted); }
  .at .hot { color: var(--danger); }
  .edit { display: flex; gap: 8px; width: min(100%, 460px); margin: 14px auto 0; }
  .edit button { flex: 1; padding: 0 4px; }
  .wideBtn { width: min(100%, 460px); min-height: 48px; }
  .pill.what { top: 54px; background: rgba(28, 29, 27, .65); color: #f4f4f0; font-size: 13px; }
  .picker { position: absolute; width: 1px; height: 1px; opacity: 0; pointer-events: none; }
  .meter { height: 12px; border-radius: 6px; background: var(--bg-2); overflow: hidden; }
  .meter i { display: block; height: 100%; border-radius: 6px; background: var(--text); }
  .night { padding-top: 24px; }
  .stage { position: relative; flex: 1; min-height: 0; display: grid; place-items: center; }
  video, canvas { grid-area: 1 / 1; max-width: 100%; max-height: 100%; min-height: 0; border-radius: 12px; background: var(--bg-2); }
  .stage > video, .stage > canvas { position: absolute; inset: 0; margin: auto; }
  video { transform: scaleX(-1); }
  .off { visibility: hidden; }
  .pill { position: absolute; top: 14px; left: 14px; display: flex; align-items: center; gap: 8px; padding: 5px 12px; border-radius: 8px; background: var(--rec-bg); color: var(--rec-ink); font: 800 14px var(--display); }
  .pill i { width: 9px; height: 9px; border-radius: 50%; background: var(--rec); }
  .warn { left: auto; right: 14px; background: var(--warn-bg); color: var(--warn-ink); }
  .play { position: absolute; width: 56px; height: 56px; padding: 0; border: 0; border-radius: 50%; background: rgba(252, 252, 250, .94); color: #292925; }
  .playing { opacity: 0; }
  .stage:hover .playing, .playing:focus-visible { opacity: 1; }
  .present { position: absolute; inset: 0; display: grid; place-items: center; container-type: size; touch-action: none; }
  .present :global(canvas) { width: min(100cqw, 177.78cqh); height: auto; border-radius: 14px; }
  .present.inside { position: static; container-type: normal; }
  .present.inside :global(canvas) { width: 100%; }
  .icon[aria-pressed='true'] { background: var(--dark); border-color: var(--dark); color: var(--on-dark); }
  .bar { flex: none; display: flex; gap: 4px; height: 6px; margin-top: 14px; }
  .bar i { flex: 0 1 0; border-radius: 3px; background: var(--border); }
  .bar .on { background: #c97a6a; }
  .bar .rest { background: none; }
  .strip { flex: none; padding-top: 8px; }
  footer { flex: none; min-height: 84px; display: flex; align-items: center; justify-content: center; gap: 12px; }
  .hint { display: none; flex: none; align-items: center; justify-content: center; gap: 6px; min-height: 28px; padding-bottom: 14px; font-size: 13px; color: var(--muted); }
  .hint kbd { padding: 1px 7px; border: 1px solid var(--border); border-radius: 5px; background: var(--surface); color: var(--text); font: 500 12px var(--mono); }
  .hint kbd:not(:first-child):not(kbd + kbd) { margin-left: 10px; }
  @media (hover: hover) and (min-width: 600px) { .hint { display: flex; } }
  .dot { width: 11px; height: 11px; border-radius: 50%; background: var(--rec-dot); }
  @media (max-width: 599px) {
    main { padding-inline: 16px; }
    .night { padding-top: 16px; }
    footer { gap: 8px; }
    footer .main { flex: 1; padding: 0 12px; }
    footer button { min-height: 48px; }
    .icon, .edit button { min-height: 48px; }
    .icon { width: 48px; }
    .mid { align-items: center; }
    .mid .left:not(.low) { display: none; }
    header { gap: 8px; }
    .brand { flex-direction: column; gap: 0; }
    .logo { line-height: 1.3; }
    .left { font-size: 12px; }
  }
</style>
