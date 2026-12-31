// Menguji alur penuh dengan kamera tiruan: node tests/e2e.mjs [msedge|chrome|chromium] [folder hasil] [utama|presentasi]
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { preview } from 'vite';

const browser = process.argv[2] ?? 'msedge';
const part = process.argv[4];
const out = process.argv[3] ?? mkdtempSync(join(tmpdir(), 'rekamcut-'));
mkdirSync(out, { recursive: true });
const server = await preview({ preview: { port: 0, host: '127.0.0.1' }, logLevel: 'error' });
const url = `http://127.0.0.1:${server.httpServer.address().port}/`;
const ctx = await chromium.launchPersistentContext(mkdtempSync(join(tmpdir(), 'rekamcut-profil-')), {
  ...(process.env.BROWSER_PATH ? { executablePath: process.env.BROWSER_PATH } : browser === 'chromium' ? {} : { channel: browser }),
  headless: true,
  viewport: { width: 1100, height: 720 },
  permissions: ['camera', 'microphone'],
  args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'],
});
const problems = [];
const watch = (p) => {
  p.on('console', (m) => ['error', 'warning'].includes(m.type()) && problems.push(m.text()));
  p.on('pageerror', (e) => problems.push(String(e)));
  p.on('request', (r) => !/^(http:\/\/127\.0\.0\.1|blob:|data:)/.test(r.url()) && problems.push(`keluar: ${r.url()}`));
};
const ok = (s) => console.log(`[${browser}] ok  ${s}`);
let page = await ctx.newPage();
watch(page);
const btn = (name) => page.getByRole('button', { name, exact: typeof name === 'string' });
const knob = (name = 'Posisi') => page.getByRole('slider', { name });
const len = async () => +(await knob().getAttribute('aria-valuemax'));
const now = async () => +(await knob().getAttribute('aria-valuenow'));
const shot = (n) => page.screenshot({ path: join(out, `${browser}-${n}.png`) });
const near = (a, b, d, s) => assert.ok(Math.abs(a - b) <= d, `${s}: ${a}, harusnya sekitar ${b}`);
// Ketukan tepat sesudah tombol berganti memang diabaikan, jadi tunggu sebentar seperti orang sungguhan.
const tap = async (name) => {
  await page.waitForTimeout(450);
  await btn(name).click();
};
const recordFor = async (name, ms) => {
  await tap(name);
  await page.getByText(/^Merekam \d/).waitFor();
  await page.waitForTimeout(ms);
};

const undo = async (want) => {
  await page.waitForTimeout(450);
  await page.locator('.edit').getByRole('button', { name: 'Urungkan' }).click();
  await page.waitForFunction((n) => Math.abs(+document.querySelector('[aria-label=Posisi]')?.ariaValueMax - n) < 0.05, want);
};

try {
  await page.goto(url);
  await btn('Rekam').waitFor();
  await page.waitForTimeout(500);
  await shot('1-siap');

  if (part !== 'presentasi') {
  await recordFor('Rekam', 4000);
  await shot('2-merekam');
  await tap('Jeda');
  await knob().waitFor();
  near(await len(), 4, 0.7, 'durasi rekaman pertama');
  near(await now(), await len(), 0.01, 'garis di akhir');
  ok('rekam lalu jeda');

  await tap('Kamera & mic');
  await page.waitForFunction(() => +document.querySelector('.meter').ariaValueNow > 0.05);
  await page.getByRole('button', { name: 'Rekam 3 detik' }).click();
  await page.getByText('Bicara sekarang').waitFor();
  await page.getByText('Ini suaramu').waitFor();
  await shot('2b-mic');
  await page.getByText('Coba bicara').waitFor();
  await btn('Selesai').click();
  ok('cek suara mic');

  await knob().press('Home');
  await knob().press('ArrowRight');
  await knob().press('ArrowRight');
  await btn('Rekam ulang dari 00:02').waitFor();
  await page.waitForTimeout(300);
  await shot('3-jeda');
  await recordFor('Rekam ulang dari 00:02', 3000);
  await tap('Jeda');
  await knob().waitFor();
  const joined = await len();
  near(joined, 4.8, 0.9, 'durasi sesudah lanjut dari 00:02');
  ok('lanjut dari detik 2 mengganti sisanya');

  await knob().press('Home');
  await btn('Putar').click();
  await page.waitForTimeout(2500);
  near(await now(), 2.4, 0.5, 'posisi putar melewati sambungan');
  await page.waitForTimeout(3300);
  await btn('Putar').waitFor();
  near(await now(), joined, 0.05, 'putar sampai habis');
  ok('putar melewati sambungan');

  await tap('Potong');
  await knob('Akhir bagian').press('Shift+ArrowLeft');
  await shot('4-tandai');
  await tap(/^Buang/);
  await knob().waitFor();
  const cut = await len();
  near(cut, joined - 2.9, 0.05, 'durasi sesudah buang');
  await page.getByText('Dibuang 2,9 dtk').waitFor();
  await undo(joined);
  near(await len(), joined, 0.01, 'durasi sesudah urungkan');
  ok('buang dan urungkan');

  await tap('Simpan');
  await shot('5-simpan');
  await page.getByLabel('Nama').fill('uji: coba');
  const wait = page.waitForEvent('download');
  await page.locator('dialog[open]').getByRole('button', { name: 'Simpan' }).click();
  const dl = await wait;
  assert.equal(dl.suggestedFilename(), 'uji- coba.mp4');
  await dl.saveAs(join(out, `${browser}.mp4`));
  console.log(`[${browser}] durasi ${joined}`);
  ok('simpan MP4');

  // Menyisipkan rekaman baru: yang lama tetap utuh, dan garisnya berhenti di ujung sisipan.
  await knob().press('Home');
  await knob().press('ArrowRight');
  await tap('Sisipkan');
  await shot('5b-sisipkan');
  await recordFor('Rekam sekarang', 2000);
  await page.getByText('bagian lain aman').waitFor();
  await shot('5c-menyisipkan');
  await tap('Jeda');
  await knob().waitFor();
  const inserted = (await len()) - joined;
  near(inserted, 2, 0.8, 'panjang sisipan');
  near(await now(), 1 + inserted, 0.05, 'garis di ujung sisipan');
  await undo(joined);
  ok('sisipkan rekaman, lalu urungkan');

  // Mengganti bagian dengan video dari perangkat. Hasil simpan tadi dipakai sebagai videonya.
  const imported = join(out, `${browser}.mp4`);
  await knob().press('Home');
  await knob().press('ArrowRight');
  await tap('Potong');
  await btn('Maju sedikit').click();
  near(+(await knob('Awal bagian').getAttribute('aria-valuenow')), 1.1, 0.01, 'geser halus');
  await tap('Ganti');
  await shot('5d-ganti');
  const choose = page.waitForEvent('filechooser');
  await btn('Ambil dari perangkat').click();
  await (await choose).setFiles(imported);
  await page.getByText('yang lama diganti').waitFor();
  near(await len(), joined * 2 - 2.9, 0.1, 'panjang sesudah diganti');
  await shot('5e-diganti');
  await tap('Simpan');
  const mixed = page.waitForEvent('download');
  await page.locator('dialog[open]').getByRole('button', { name: 'Simpan' }).click();
  await (await mixed).saveAs(join(out, `${browser}-campur.mp4`));
  await page.getByText('Tersimpan di unduhan').waitFor();
  await shot('5f-tersimpan');
  ok('ganti bagian dengan video lain, lalu simpan');
  await page.reload();
  await knob().waitFor();
  near(await len(), joined * 2 - 2.9, 0.1, 'video dari luar tetap ada sesudah dimuat ulang');
  await undo(joined);

  // Berkas yang bukan video ditolak tanpa mengubah apa pun.
  await tap('Sisipkan');
  const wrong = page.waitForEvent('filechooser');
  await btn('Ambil dari perangkat').click();
  await (await wrong).setFiles({ name: 'rusak.mp4', mimeType: 'video/mp4', buffer: Buffer.from('bukan video') });
  await page.getByText('tidak bisa dibuka di browser ini').waitFor();
  near(await len(), joined, 0.01, 'durasi sesudah berkas ditolak');
  ok('video dari luar bertahan, berkas rusak ditolak');

  await recordFor('Lanjut', 3500);
  const next = await ctx.newPage();
  await page.close({ runBeforeUnload: false });
  page = next;
  watch(page);
  await page.goto(url);
  await knob().waitFor();
  near(await len(), joined + 2.5, 1.6, 'durasi sesudah halaman mati');
  ok('pulih sesudah halaman mati');

  await page.setViewportSize({ width: 390, height: 780 });
  await knob().press('ArrowLeft');
  await page.waitForTimeout(400);
  await shot('6-hp-jeda');
  const wide = await page.evaluate(() => document.documentElement.scrollWidth);
  assert.ok(wide <= 390, `melebar di HP: ${wide}`);
  await recordFor(/^Rekam ulang/, 800);
  await shot('7-hp-merekam');
  await tap('Jeda');
  await knob().waitFor();
  ok('ukuran HP');

  // Bahan mentah yang rusak: diberi tahu, dan tidak dihapus.
  const before = await len();
  await page.evaluate(
    () =>
      new Promise((done) => {
        const open = indexedDB.open('rekamcut');
        open.onsuccess = () => {
          const t = open.result.transaction(['project', 'chunks'], 'readwrite');
          t.objectStore('chunks').add({ clip: 'rusak', data: new Uint8Array(200_000) });
          const p = t.objectStore('project');
          const got = p.get('main');
          got.onsuccess = () => p.put({ ...got.result, pending: { clip: 'rusak', base: [] } }, 'main');
          t.oncomplete = () => (open.result.close(), done());
        };
      }),
  );
  const clean = problems.length;
  await page.reload();
  await page.getByText('belum hilang').waitFor();
  await knob().waitFor();
  near(await len(), before, 0.01, 'rekaman lama tetap ada');
  const left = await page.evaluate(
    () =>
      new Promise((done) => {
        const open = indexedDB.open('rekamcut');
        open.onsuccess = () => {
          const n = open.result.transaction('chunks').objectStore('chunks').count();
          n.onsuccess = () => (open.result.close(), done(n.result));
        };
      }),
  );
  assert.equal(left, 1);
  problems.length = clean;
  ok('rekaman rusak tidak dihapus');

  await btn('Baru').click();
  await btn('Hapus').click();
  await btn('Rekam').waitFor();
  await page.reload();
  await btn('Rekam').waitFor();
  ok('mulai baru');
  }

  if (part !== 'utama') {
  await page.setViewportSize({ width: 1100, height: 720 });
  // Pintasan: mulai, salah ngomong, jeda, mundur, rekam lagi. Semuanya tanpa tetikus.
  await btn('Kamera & mic').click();
  await btn('Selesai').click();
  await page.waitForTimeout(500);
  await shot('8-pintasan');
  await page.keyboard.press('Space');
  await page.getByText(/^Merekam \d/).waitFor();
  await page.waitForTimeout(4000);
  await page.keyboard.press('Space');
  await knob().waitFor();
  const spoken = await len();
  await page.waitForTimeout(500);
  await page.keyboard.press('ArrowLeft');
  await page.keyboard.press('ArrowLeft');
  near(await now(), spoken - 2, 0.05, 'mundur dua detik');
  await shot('8b-pintasan-jeda');
  await page.keyboard.press('r');
  await page.getByText(/^Merekam \d/).waitFor();
  await page.waitForTimeout(2500);
  await page.keyboard.press('Space');
  await knob().waitFor();
  near(await len(), spoken + 0.4, 0.9, 'dua detik terakhir diganti');
  await page.waitForTimeout(500);
  await page.keyboard.press('ArrowLeft');
  const heard = await now();
  await page.keyboard.press('Space');
  await page.waitForTimeout(500);
  assert.ok((await now()) > heard, 'Spasi memutar');
  ok('merekam ulang hanya dengan pintasan');
  await btn('Baru').click();
  await btn('Hapus').click();
  await btn('Rekam').waitFor();

  // Presentasi: layar tiruan digabung dengan muka, dan tata letaknya berganti saat merekam.
  await btn('Presentasi').click();
  await btn('Berhenti berbagi').waitFor();
  await page.waitForTimeout(800);
  await shot('9-presentasi');
  const view = page.getByLabel(/^Pratinjau presentasi/);
  const corner = () => page.evaluate(() => JSON.parse(localStorage.getItem('presentasi') ?? '{}'));
  await recordFor('Rekam', 2500);
  await btn('Muka di samping kiri').click();
  await page.waitForTimeout(1500);
  await shot('10-samping');
  await btn('Muka kanan bawah').click();
  const area = await view.locator('canvas').boundingBox();
  const spot = (x, y) => [area.x + area.width * x, area.y + area.height * y];
  await page.mouse.move(...spot(0.88, 0.8));
  await page.mouse.down();
  await page.mouse.move(...spot(0.5, 0.5), { steps: 5 });
  await page.mouse.up();
  const l = await corner();
  assert.ok(l.x > 0.2 && l.x < 0.8 && l.y < 0.8, `muka terseret: ${JSON.stringify(l)}`);
  await page.mouse.move(...spot(0.2, 0.3));
  await page.waitForTimeout(1500);
  await shot('11-penunjuk');
  await tap('Jeda');
  await knob().waitFor();
  const shown = await len();
  assert.ok(shown > 4.5 && shown < 9, `durasi presentasi ${shown}`);
  await knob().press('Home');
  await page.waitForTimeout(600);
  await shot('12-presentasi-jeda');
  await tap('Presentasi');
  await page.waitForTimeout(500);
  await shot('13-atur');
  await btn('Tanpa muka').click();
  await btn('Selesai').click();
  await recordFor(/^Rekam ulang|^Lanjut/, 1500);
  await tap('Jeda');
  await knob().waitFor();
  await btn('Simpan').click();
  const [got] = await Promise.all([page.waitForEvent('download'), page.locator('dialog[open]').getByRole('button', { name: 'Simpan' }).click()]);
  await got.saveAs(join(out, `${browser}-presentasi.mp4`));
  ok('presentasi direkam, ditata ulang, dan disimpan');
  }

  assert.deepEqual(problems, []);
  ok('tanpa error dan tanpa koneksi keluar');
} catch (e) {
  console.log(`[${browser}] GAGAL`, e.message, problems);
  await shot('gagal').catch(() => {});
  process.exitCode = 1;
} finally {
  await ctx.close();
  await server.close();
}
