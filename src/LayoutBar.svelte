<script lang="ts">
  import { CHOICES, chosen, type Layout } from './lib/layout.ts';

  let { layout, onchange }: { layout: Layout; onchange: (l: Layout) => void } = $props();
  const plain = $derived(layout.place === 'penuh' || layout.place === 'tanpa');
</script>

<div class="tools" role="group" aria-label="Tata letak presentasi">
  {#each CHOICES as c (c.name)}
    <button aria-label={c.name} title={c.name} aria-pressed={chosen(layout, c.set)} onclick={() => onchange({ ...layout, ...c.set })}>
      <svg width="26" height="18" viewBox="-1 -1 26 18" aria-hidden="true">
        <rect x="0" y="0" width="24" height="16" rx="2" fill="none" stroke="currentColor" stroke-width="1.4" />
        {#if c.screen.w && c.screen.w < 24}<rect x={c.screen.x + 1} y={c.screen.y + 1} width={c.screen.w - 2} height={c.screen.h - 2} rx="1" fill="none" stroke="currentColor" />{/if}
        {#if c.face.w === 24}<circle cx="12" cy="6.5" r="3" fill="currentColor" /><path d="M5.5 15a6.5 5 0 0113 0z" fill="currentColor" />
        {:else if c.face.w}<rect x={c.face.x + (c.screen.w < 24 ? 1.5 : 0)} y={c.face.y} width={c.screen.w < 24 ? 5.5 : c.face.w} height={c.face.h} rx="1.5" fill="currentColor" />{/if}
      </svg>
    </button>
  {/each}
  <span class="more">
    <button class="word" disabled={plain} onclick={() => onchange({ ...layout, size: ((layout.size + 1) % 3) as 0 | 1 | 2 })}>Ukuran: {['kecil', 'sedang', 'besar'][layout.size]}</button>
    <button class="word" disabled={plain} onclick={() => onchange({ ...layout, round: !layout.round })}>Bentuk: {layout.round ? 'bulat' : 'kotak'}</button>
    <button class="word" aria-pressed={layout.pointer} onclick={() => onchange({ ...layout, pointer: !layout.pointer })}>Penunjuk</button>
  </span>
</div>

<style>
  .tools { flex: none; display: flex; flex-wrap: wrap; justify-content: center; gap: 6px; padding-top: 12px; }
  .more { display: flex; flex-wrap: wrap; justify-content: center; gap: 6px; }
  button { width: 44px; padding: 0; }
  .word { width: auto; padding: 0 12px; font-size: 13px; }
  [aria-pressed='true'] { background: var(--dark); border-color: var(--dark); color: var(--on-dark); }
</style>
