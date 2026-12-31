import assert from 'node:assert/strict';
import { test } from 'node:test';
import { arrange, CHOICES, dragged, fit, HEIGHT, START, WIDTH } from '../src/lib/layout.ts';

test('muka selalu utuh di dalam bingkai, dan tidak menutupi layar kalau di samping', () => {
  for (const c of CHOICES) for (const size of [0, 1, 2] as const) for (const round of [true, false]) {
    const { screen, face } = arrange({ ...START, ...c.set, size, round });
    for (const b of [screen, face]) if (b) assert.ok(b.x >= 0 && b.y >= 0 && b.x + b.w <= WIDTH && b.y + b.h <= HEIGHT, c.name);
    if (c.set.place === 'kiri') assert.ok(face!.x + face!.w < screen!.x);
    if (c.set.place === 'kanan') assert.ok(screen!.x + screen!.w < face!.x);
  }
});

test('muka yang diseret berhenti di tepi', () => {
  assert.deepEqual([dragged(START, -500, 9999).x, dragged(START, -500, 9999).y], [0, 1]);
  const l = dragged({ ...START, place: 'kiri' }, 700, 300);
  const { face } = arrange(l);
  assert.deepEqual([l.place, Math.round(face!.x), Math.round(face!.y)], ['atas', 700, 300]);
});

test('layar tegak muat tanpa terpotong', () => {
  assert.deepEqual(fit(1080, 1920, { x: 0, y: 0, w: 1920, h: 1080 }), { x: 656.25, y: 0, w: 607.5, h: 1080 });
});
