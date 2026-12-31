/** Potongan dari satu klip rekaman. Videonya sendiri tidak pernah diubah. */
export type Segment = { clip: string; in: number; out: number };

/** Potongan yang lebih pendek dari ini (detik) dibuang. */
const MIN = 0.04;

export const length = (s: Segment) => s.out - s.in;
export const total = (segs: Segment[]) => segs.reduce((n, s) => n + length(s), 0);

/** Isi garis waktu antara detik a dan b. */
export function slice(segs: Segment[], a: number, b: number): Segment[] {
  const out: Segment[] = [];
  let start = 0;
  for (const s of segs) {
    const from = Math.max(a, start);
    const to = Math.min(b, start + length(s));
    if (to - from >= MIN) out.push({ clip: s.clip, in: s.in + from - start, out: s.in + to - start });
    start += length(s);
  }
  return out;
}

export const keepBefore = (segs: Segment[], t: number) => slice(segs, 0, t);

export const keepAfter = (segs: Segment[], t: number) => slice(segs, t, Infinity);

/** Mengganti a..b. Kalau a sama dengan b, berarti menyisipkan tanpa membuang apa pun. */
export const replace = (segs: Segment[], a: number, b: number, ...fresh: Segment[]) => [
  ...keepBefore(segs, a),
  ...fresh,
  ...keepAfter(segs, b),
];

export const remove = (segs: Segment[], a: number, b: number) => replace(segs, a, b);

/** Segmen dan detik sumber untuk posisi t. */
export function locate(segs: Segment[], t: number) {
  let start = 0;
  for (let i = 0; i < segs.length; i++) {
    const end = start + length(segs[i]);
    if (t < end || i === segs.length - 1) {
      const src = Math.min(segs[i].in + Math.max(0, t - start), segs[i].out - 0.001);
      return { index: i, start, src };
    }
    start = end;
  }
  return null;
}

export function clock(t: number, tenths = false) {
  const n = Math.max(0, Math.floor(t * 10 + 1e-6));
  const s = Math.floor(n / 10);
  const base = `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`;
  return tenths ? `${base},${n % 10}` : base;
}
