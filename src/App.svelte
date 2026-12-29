<script lang="ts">
  import { onMount, tick } from 'svelte';
  import Strip from './Strip.svelte';
  import { clearTemp, exportVideo } from './lib/export.ts';
  import { buildClip, readPeaks } from './lib/media.ts';
  import { Player } from './lib/player.ts';
  import { BYTES_PER_SECOND, record, Unsupported, type Recording } from './lib/recorder.ts';
  import * as store from './lib/store.ts';
  import { clock, keepBefore, remove, total, type Segment } from './lib/timeline.ts';

  type Mode = 'memuat' | 'siap' | 'merekam' | 'jeda';
  let mode = $state<Mode>('memuat');
  let busy = $state(false);
  let error = $state('');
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

  const clips = new Map<string, store.Clip>();
  const segs = $derived(history[history.length - 1]);
  const all = $derived(total(segs));
  const atEnd = $derived(all - head <= 0.05);

  let live = $state<HTMLVideoElement>()!;
  let shot = $state<HTMLCanvasElement>()!;
  let deviceDlg: HTMLDialogElement;
  let saveDlg: HTMLDialogElement;
  let newDlg: HTMLDialogElement;
  let audio: AudioContext;
  let player: Player;
  let rec: Recording | null = null;
  let pending: store.Project['pending'] = null;
  let ticker = 0;
  let wake: WakeLockSentinel | null = null;
  let abort: AbortController | null = null;

  $effect(() => {
    if (live) live.srcObject = stream;
  });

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
    return () => stream?.getTracks().forEach((t) => t.stop());
  });

  async function listDevices() {
    devices = (await navigator.mediaDevices.enumerateDevices()).filter((d) => d.deviceId);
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

  const start = () =>
    act(async () => {
      player?.stop();
      playing = false;
      mark = null;
      void audio.resume();
      if (!stream) await openCamera();
      const kept = keepBefore(segs, head);
      const clip = crypto.randomUUID();
      void navigator.storage?.persist?.();
      pending = { clip, base: kept };
      await store.saveProject({ history, pending });
      rec = await record(stream!, clip, (e) => void halt(explain(e) + ' Rekaman sampai sini aman.'));
      base = total(kept);
      elapsed = 0;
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
  function join(kept: Segment[], clip: store.Clip): Segment[] {
    const last = kept.at(-1);
    if (!last) return [{ clip: clip.id, in: clip.start, out: clip.end }];
    const before = clips.get(last.clip);
    const natural = before && before.voiceEnd > last.in + 0.1 && Math.abs(last.out - before.end) < 0.06;
    return [
      ...kept.slice(0, -1),
      natural ? { ...last, out: Math.min(last.out, before.voiceEnd) } : last,
      { clip: clip.id, in: clip.voiceStart, out: clip.end },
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
      ? [...history, join(p.base, clip)]
      : history;
    await store.commitClip(p.clip, clip, { history: next, pending: null });
    if (clip) clips.set(clip.id, clip);
    history = next;
    void fillWaves();
    if (failed) throw failed;
  }

  async function pause() {
    head = total(history[history.length - 1]);
    mode = history.length > 1 ? 'jeda' : 'siap';
    await tick();
    // Gambar menyusul. Tombol tidak perlu menunggunya.
    if (mode === 'jeda') show().catch((e) => (error = explain(e)));
  }

  async function halt(message = '') {
    // Kegagalan bisa datang saat tindakan lain belum selesai. Jangan sampai terlewat.
    while (busy) await new Promise((r) => setTimeout(r, 50));
    if (mode !== 'merekam') return;
    await act(async () => {
      try {
        await finish();
      } finally {
        await pause();
      }
    });
    if (message) error = message;
  }

  async function show() {
    player ??= new Player(clips, audio, shot);
    player.onTime = (t) => (head = t);
    player.onEnd = () => (playing = false);
    await player.seek(segs, head);
  }

  function seek(t: number) {
    playing = false;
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
    seek(a);
  }

  const cut = () =>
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
      } else await pause();
    });

  const reset = () =>
    act(async () => {
      newDlg.close();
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
    abort = new AbortController();
    try {
      const blob = await exportVideo(segs, clips, (n) => (progress = n), abort.signal);
      const url = URL.createObjectURL(blob);
      const file = name.trim().replace(/[\\/:*?"<>|\x00-\x1f]/g, '-').slice(0, 80) || 'Rekaman';
      Object.assign(document.createElement('a'), { href: url, download: `${file}.mp4` }).click();
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
      saveDlg.close();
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

  function changeDevice() {
    localStorage.setItem('kamera', camId);
    localStorage.setItem('mic', micId);
    void act(openCamera);
  }

  function keys(e: KeyboardEvent) {
    if (e.repeat || busy || document.querySelector('dialog[open]')) return;
    const onButton = e.target instanceof HTMLButtonElement;
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') {
      if (mode === 'jeda') void undo();
    } else if (e.ctrlKey || e.metaKey || e.altKey) return;
    else if (e.key.toLowerCase() === 'r') {
      if (mode === 'merekam') void halt();
      else if (mode === 'jeda' ? !mark : stream) void start();
    } else if (e.key === ' ' && mode === 'jeda' && !onButton) toggle();
    else if (e.key === 'Escape' && mark) mark = null;
    else return;
    e.preventDefault();
  }
</script>

<svelte:window
  onkeydown={keys}
  onbeforeunload={(e) => (mode === 'merekam' || saving) && e.preventDefault()}
/>

<main class={{ night: mode === 'merekam' }}>
  {#if mode !== 'merekam'}
    <header>
      <span class="brand">
        <span class="logo">RekamCut</span>
        {#if minutes !== null && mode !== 'memuat'}
          <span class={['left', { low: minutes < 10 }]}>Cukup ±{minutes} menit</span>
        {/if}
      </span>
      {#if mode === 'jeda'}
        <span class="group">
          <button disabled={busy} onclick={() => newDlg.showModal()}>Baru</button>
          <button disabled={busy || !!mark} onclick={() => { player.stop(); playing = false; saveDlg.showModal(); }}>Simpan</button>
        </span>
      {:else if stream}
        <button onclick={() => deviceDlg.showModal()}>Kamera &amp; mic</button>
      {/if}
    </header>
  {/if}

  {#if error}<p class="error" role="alert">{error}</p>{/if}

  <div class="stage">
    <!-- svelte-ignore a11y_media_has_caption -->
    <video bind:this={live} class={{ off: mode === 'jeda' || !stream }} autoplay muted playsinline aria-label="Pratinjau kamera"></video>
    <canvas bind:this={shot} class={{ off: mode !== 'jeda' }} width="1280" height="720"></canvas>
    {#if mode === 'merekam'}
      <div class="pill"><i></i>Merekam <span class="mono">{clock(base + elapsed)}</span></div>
      {#if quiet}<div class="pill warn" role="alert">Mic tidak terdengar</div>
      {:else if minutes !== null && minutes < 5}<div class="pill warn" role="alert">Ruang tinggal ±{minutes} menit</div>{/if}
    {:else if mode === 'jeda'}
      <button class={['play', { playing }]} aria-label={playing ? 'Berhenti' : 'Putar'} onclick={toggle}>
        <svg width="18" height="20" aria-hidden="true"><path d={playing ? 'M2 2h5v16H2zM11 2h5v16h-5z' : 'M3 2l14 8-14 8z'} fill="currentColor" /></svg>
      </button>
    {/if}
  </div>

  {#if mode === 'merekam'}
    <div class="bar" aria-hidden="true">
      {#if base > 0}<i style:flex-grow={base}></i>{/if}<i class="on" style:flex-grow={elapsed}></i>
      <i class="rest" style:flex-grow={Math.max(10, (base + elapsed) * 0.25)}></i>
    </div>
  {:else if mode === 'jeda'}
    <div class="strip"><Strip {waves} {segs} {clips} {head} {mark} onhead={seek} onmark={(m) => { seek(m.a === mark?.a ? Math.max(m.a, m.b - 0.05) : m.a); mark = m; }} /></div>
  {/if}

  <footer>
    {#if mode === 'merekam'}
      <button class="main" disabled={busy} onclick={() => halt()}>
        <svg width="12" height="14" aria-hidden="true"><path d="M1 1h3.5v12H1zM7.5 1H11v12H7.5z" fill="currentColor" /></svg>{busy ? 'Menyiapkan…' : 'Jeda'}
      </button>
    {:else if mode === 'jeda' && mark}
      <button onclick={() => (mark = null)}>Batal</button>
      <button class="main" disabled={busy} onclick={cut}>Buang {(mark.b - mark.a).toFixed(1).replace('.', ',')} dtk</button>
    {:else if mode === 'jeda'}
      <button disabled={busy} onclick={undo} aria-label="Urungkan">
        <svg width="18" height="18" viewBox="0 0 18 18" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 3L2.5 6.5 6 10M3 6.5h7.5a4.5 4.5 0 010 9H7" /></svg><span class="wide">Urungkan</span>
      </button>
      <button class="main" disabled={busy} onclick={start}><i class="dot"></i>Lanjut{atEnd ? '' : ` dari ${clock(head)}`}</button>
      <button disabled={busy} onclick={startMark}>Tandai</button>
    {:else if mode === 'siap'}
      {#if stream}
        <button class="main" disabled={busy} onclick={start}><i class="dot"></i>Rekam</button>
      {:else}
        <button class="main" disabled={busy} onclick={() => act(openCamera)}>Nyalakan kamera</button>
      {/if}
    {/if}
  </footer>
</main>

<dialog bind:this={deviceDlg} aria-labelledby="d1">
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
    <div class="actions"><button class="main" onclick={() => deviceDlg.close()}>Selesai</button></div>
  </div>
</dialog>

<dialog bind:this={saveDlg} aria-labelledby="d2" onclose={() => abort?.abort()}>
  <form onsubmit={save}>
    <h2 id="d2">Simpan video</h2>
    {#if saving}
      <progress max="1" value={progress} aria-label="Menyimpan"></progress>
      <span class="mono">{Math.round(progress * 100)}%</span>
    {:else}
      <label>Nama<input bind:value={name} placeholder="Rekaman" maxlength="80" autocomplete="off" /></label>
      <span class="mono">{clock(all)}</span>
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
  .bar { flex: none; display: flex; gap: 4px; height: 6px; margin-top: 14px; }
  .bar i { flex: 0 1 0; border-radius: 3px; background: var(--border); }
  .bar .on { background: #c97a6a; }
  .bar .rest { background: none; }
  .strip { flex: none; padding-top: 8px; }
  footer { flex: none; min-height: 96px; display: flex; align-items: center; justify-content: center; gap: 12px; }
  .dot { width: 11px; height: 11px; border-radius: 50%; background: var(--rec-dot); }
  @media (max-width: 599px) {
    main { padding-inline: 16px; }
    .night { padding-top: 16px; }
    footer { gap: 8px; }
    footer .main { flex: 1; padding: 0 12px; }
    footer button { min-height: 48px; }
    .wide { display: none; }
    .brand { flex-direction: column; gap: 0; }
    .logo { line-height: 1.3; }
    .left { font-size: 12px; }
  }
</style>
