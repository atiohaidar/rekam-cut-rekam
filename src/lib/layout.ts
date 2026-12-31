/** Letak muka terhadap layar yang dibagikan. */
export type Place = 'atas' | 'kiri' | 'kanan' | 'penuh' | 'tanpa';
export type Layout = {
  place: Place;
  /** Untuk muka di atas slide: 0..1 dari ruang yang tersedia, jadi 0 dan 1 selalu tepat di tepi. */
  x: number;
  y: number;
  size: 0 | 1 | 2;
  round: boolean;
  pointer: boolean;
};
export type Box = { x: number; y: number; w: number; h: number };

export const WIDTH = 1920;
export const HEIGHT = 1080;
const GAP = 40;

export const START: Layout = { place: 'atas', x: 1, y: 1, size: 1, round: true, pointer: true };

export const CHOICES: { name: string; set: Partial<Layout>; face: Box; screen: Box }[] = [
  { name: 'Muka kiri atas', set: { place: 'atas', x: 0, y: 0 }, face: { x: 2, y: 2, w: 7, h: 6 }, screen: { x: 0, y: 0, w: 24, h: 16 } },
  { name: 'Muka kanan atas', set: { place: 'atas', x: 1, y: 0 }, face: { x: 15, y: 2, w: 7, h: 6 }, screen: { x: 0, y: 0, w: 24, h: 16 } },
  { name: 'Muka kiri bawah', set: { place: 'atas', x: 0, y: 1 }, face: { x: 2, y: 8, w: 7, h: 6 }, screen: { x: 0, y: 0, w: 24, h: 16 } },
  { name: 'Muka kanan bawah', set: { place: 'atas', x: 1, y: 1 }, face: { x: 15, y: 8, w: 7, h: 6 }, screen: { x: 0, y: 0, w: 24, h: 16 } },
  { name: 'Muka di samping kiri', set: { place: 'kiri' }, face: { x: 0, y: 2, w: 7, h: 12 }, screen: { x: 9, y: 2, w: 15, h: 12 } },
  { name: 'Muka di samping kanan', set: { place: 'kanan' }, face: { x: 17, y: 2, w: 7, h: 12 }, screen: { x: 0, y: 2, w: 15, h: 12 } },
  { name: 'Muka penuh', set: { place: 'penuh' }, face: { x: 0, y: 0, w: 24, h: 16 }, screen: { x: 0, y: 0, w: 0, h: 0 } },
  { name: 'Tanpa muka', set: { place: 'tanpa' }, face: { x: 0, y: 0, w: 0, h: 0 }, screen: { x: 0, y: 0, w: 24, h: 16 } },
];

export const chosen = (l: Layout, set: Partial<Layout>) =>
  l.place === set.place && (l.place !== 'atas' || (l.x === set.x && l.y === set.y));

/** Tempat layar dan muka di dalam bingkai. null berarti tidak ditampilkan. */
export function arrange(l: Layout): { screen: Box | null; face: Box | null } {
  const whole = { x: 0, y: 0, w: WIDTH, h: HEIGHT };
  if (l.place === 'tanpa') return { screen: whole, face: null };
  if (l.place === 'penuh') return { screen: null, face: whole };
  if (l.place === 'atas') {
    const h = [240, 330, 450][l.size];
    const w = l.round ? h : Math.round((h * 4) / 3);
    return { screen: whole, face: { x: GAP + l.x * (WIDTH - w - 2 * GAP), y: GAP + l.y * (HEIGHT - h - 2 * GAP), w, h } };
  }
  const w = [360, 460, 580][l.size];
  const h = l.round ? w : Math.min(HEIGHT - 2 * GAP, Math.round((w * 4) / 3));
  const face = { x: l.place === 'kiri' ? GAP : WIDTH - GAP - w, y: (HEIGHT - h) / 2, w, h };
  const room = WIDTH - w - 3 * GAP;
  return { screen: { x: l.place === 'kiri' ? w + 2 * GAP : GAP, y: GAP, w: room, h: HEIGHT - 2 * GAP }, face };
}

/** Muat seluruhnya di dalam kotak tanpa terpotong. */
export function fit(w: number, h: number, box: Box): Box {
  const s = Math.min(box.w / w, box.h / h);
  return { x: box.x + (box.w - w * s) / 2, y: box.y + (box.h - h * s) / 2, w: w * s, h: h * s };
}

/** Bagian tengah gambar yang mengisi kotak sampai penuh. */
export function crop(w: number, h: number, box: Box): Box {
  const s = Math.max(box.w / w, box.h / h);
  return { x: (w - box.w / s) / 2, y: (h - box.h / s) / 2, w: box.w / s, h: box.h / s };
}

/** Posisi baru sesudah muka diseret sehingga sudut kiri atasnya di (left, top). */
export function dragged(l: Layout, left: number, top: number): Layout {
  const { face } = arrange({ ...l, place: 'atas' });
  const at = (v: number, room: number) => Math.min(1, Math.max(0, (v - GAP) / room));
  return { ...l, place: 'atas', x: at(left, WIDTH - face!.w - 2 * GAP), y: at(top, HEIGHT - face!.h - 2 * GAP) };
}
