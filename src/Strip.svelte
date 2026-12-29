<script lang="ts">
  import { PEAK_RATE } from './lib/media.ts';
  import type { Clip } from './lib/store.ts';
  import { clock, locate, total, length, type Segment } from './lib/timeline.ts';

  type Mark = { a: number; b: number };
  let {
    waves, segs, clips, head, mark, onhead, onmark,
  }: {
    waves: number; segs: Segment[]; clips: Map<string, Clip>; head: number; mark: Mark | null;
    onhead: (t: number) => void; onmark: (m: Mark) => void;
  } = $props();

  let width = $state(0);
  let canvas: HTMLCanvasElement;
  let box: HTMLDivElement;
  let drag: 'head' | 'a' | 'b' | null = null;

  const all = $derived(total(segs));
  const pct = (t: number) => `${all ? (t / all) * 100 : 0}%`;
  const flag = $derived(`clamp(34px, ${pct(head)}, calc(100% - 34px))`);
  const dark = matchMedia('(prefers-color-scheme: dark)');
  let theme = $state(dark.matches);
  dark.addEventListener('change', () => (theme = dark.matches));

  $effect(() => {
    void theme;
    void waves; // Digambar ulang saat gelombang selesai dihitung.
    if (!width) return;
    const H = 64;
    const dpr = devicePixelRatio || 1;
    canvas.width = width * dpr;
    canvas.height = H * dpr;
    const g = canvas.getContext('2d')!;
    g.scale(dpr, dpr);
    const css = getComputedStyle(canvas);
    g.fillStyle = css.getPropertyValue('--wave');
    for (let x = 6; x < width - 5; x += 5) {
      const from = locate(segs, (x / width) * all);
      if (!from) break;
      const peaks = clips.get(segs[from.index].clip)?.peaks;
      const i = Math.floor(from.src * PEAK_RATE);
      const n = Math.max(1, Math.round((all / width) * 5 * PEAK_RATE));
      let p = 0;
      for (let k = i; k < i + n; k++) p = Math.max(p, peaks?.[k] ?? 0);
      const h = 4 + Math.min(1, Math.sqrt(p) * 1.15) * 44;
      g.fillRect(x, H / 2 - h / 2, 2.5, h);
    }
    g.fillStyle = css.getPropertyValue('--bg');
    let at = 0;
    for (const s of segs.slice(0, -1)) {
      at += length(s);
      g.fillRect((at / all) * width - 1.5, 0, 3, H);
    }
  });

  const clamp = (t: number) => Math.min(all, Math.max(0, t));
  function set(which: 'head' | 'a' | 'b', t: number) {
    t = clamp(t);
    if (which === 'head' || !mark) onhead(t);
    else if (which === 'a') onmark({ a: Math.min(t, mark.b - 0.1), b: mark.b });
    else onmark({ a: mark.a, b: Math.max(t, mark.a + 0.1) });
  }
  const timeAt = (e: PointerEvent) => {
    const r = box.getBoundingClientRect();
    return ((e.clientX - r.left) / r.width) * all;
  };
  function down(e: PointerEvent) {
    if (e.button) return;
    e.preventDefault();
    box.setPointerCapture(e.pointerId);
    const t = timeAt(e);
    drag = !mark ? 'head' : Math.abs(t - mark.a) < Math.abs(t - mark.b) ? 'a' : 'b';
    set(drag, t);
  }
  function key(e: KeyboardEvent, which: 'head' | 'a' | 'b', now: number) {
    const step = e.shiftKey ? 1 : 0.1;
    const to = {
      ArrowLeft: now - step, ArrowDown: now - step, ArrowRight: now + step, ArrowUp: now + step, Home: 0, End: all,
    }[e.key];
    if (to === undefined) return;
    e.preventDefault();
    set(which, to);
  }
</script>

{#snippet knob(which: 'head' | 'a' | 'b', t: number, name: string)}
  <div
    class={['line', which]} style:left={pct(t)} role="slider" tabindex="0" aria-label={name}
    aria-valuemin={0} aria-valuemax={all} aria-valuenow={t} aria-valuetext={clock(t, true)}
    onkeydown={(e) => key(e, which, t)}
  ></div>
{/snippet}

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="strip" bind:this={box} bind:clientWidth={width} onpointerdown={down}
  onpointermove={(e) => drag && set(drag, timeAt(e))}
  onpointerup={() => (drag = null)} onpointercancel={() => (drag = null)}
>
  <canvas bind:this={canvas}></canvas>
  {#if mark}
    <div class="sel" style:left={pct(mark.a)} style:width={pct(mark.b - mark.a)}></div>
    {@render knob('a', mark.a, 'Awal bagian')}
    {@render knob('b', mark.b, 'Akhir bagian')}
  {:else}
    {#if all - head > 0.05}
      <div class="after" style:left={pct(head)}>{#if (width * (all - head)) / all > 90}<b>Diganti</b>{/if}</div>
    {/if}
    {@render knob('head', head, 'Posisi')}
    <div class="flag mono" style:left={flag}>{clock(head)}</div>
  {/if}
</div>

<style>
  .strip { position: relative; height: 64px; margin-top: 44px; background: var(--surface); border-radius: 8px; box-shadow: 0 0 0 1px var(--border); touch-action: none; cursor: ew-resize; user-select: none; -webkit-user-select: none; }
  canvas { display: block; width: 100%; height: 64px; border-radius: 8px; }
  .after { position: absolute; inset: 0 0 0 auto; border-radius: 0 8px 8px 0; display: grid; place-items: center; background: repeating-linear-gradient(135deg, var(--border) 0 4px, color-mix(in srgb, var(--bg) 88%, transparent) 4px 8px); }
  .after b { padding: 2px 8px; border-radius: 6px; background: var(--bg); color: var(--text); font: 700 13px var(--display); }
  .sel { position: absolute; inset: 0 auto; background: repeating-linear-gradient(135deg, color-mix(in srgb, var(--text) 30%, transparent) 0 4px, transparent 4px 8px); }
  .line { position: absolute; top: -8px; width: 3px; height: 80px; margin-left: -1.5px; border-radius: 2px; background: var(--text); }
  .a::after, .b::after { content: ''; position: absolute; top: 30px; left: -5px; width: 13px; height: 20px; border-radius: 5px; background: var(--text); }
  .flag { position: absolute; top: -40px; padding: 5px 9px; transform: translateX(-50%); border-radius: 8px; background: var(--text); color: var(--bg); pointer-events: none; }
</style>
