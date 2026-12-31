import test from 'node:test';
import assert from 'node:assert/strict';
import { clock, keepBefore, locate, remove, total, type Segment, replace } from '../src/lib/timeline.ts';

const segs: Segment[] = [
  { clip: 'a', in: 0, out: 10 },
  { clip: 'b', in: 2, out: 7 },
];

test('lanjut dari tengah membuang semua sesudahnya', () => {
  assert.deepEqual(keepBefore(segs, 4), [{ clip: 'a', in: 0, out: 4 }]);
  assert.deepEqual(keepBefore(segs, 12), [segs[0], { clip: 'b', in: 2, out: 4 }]);
  assert.deepEqual(keepBefore(segs, 0), []);
  assert.deepEqual(keepBefore(segs, 15), segs);
});

test('buang bagian tengah, termasuk yang melintasi sambungan', () => {
  assert.deepEqual(remove(segs, 3, 5), [
    { clip: 'a', in: 0, out: 3 },
    { clip: 'a', in: 5, out: 10 },
    segs[1],
  ]);
  const cross = remove(segs, 8, 12);
  assert.deepEqual(cross, [{ clip: 'a', in: 0, out: 8 }, { clip: 'b', in: 4, out: 7 }]);
  assert.equal(total(cross), 11);
  assert.deepEqual(remove(segs, 0, 15), []);
});

test('sisipkan dan ganti tidak menyentuh bagian lain', () => {
  const c = { clip: 'c', in: 1, out: 3 };
  assert.deepEqual(replace(segs, 4, 4, c), [{ clip: 'a', in: 0, out: 4 }, c, { clip: 'a', in: 4, out: 10 }, segs[1]]);
  assert.deepEqual(replace(segs, 8, 12, c), [{ clip: 'a', in: 0, out: 8 }, c, { clip: 'b', in: 4, out: 7 }]);
  assert.deepEqual(replace(segs, 0, 0, c), [c, ...segs]);
  assert.deepEqual(replace(segs, 0, 15, c), [c]);
});

test('posisi dipetakan ke detik sumber', () => {
  assert.deepEqual(locate(segs, 11), { index: 1, start: 10, src: 3 });
  assert.equal(locate(segs, 10)!.index, 1);
  assert.ok(locate(segs, 99)!.src < 7);
  assert.equal(locate([], 1), null);
});

test('format waktu', () => {
  assert.equal(clock(58), '00:58');
  assert.equal(clock(72.34, true), '01:12,3');
  assert.equal(clock(-1), '00:00');
});
