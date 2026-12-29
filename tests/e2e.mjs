// Menguji alur penuh dengan kamera tiruan: node tests/e2e.mjs [msedge|chrome|chromium] [folder hasil]
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { preview } from 'vite';

const browser = process.argv[2] ?? 'msedge';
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
const btn = (name) => page.getByRole('button', { name });
const knob = (name = 'Posisi') => page.getByRole('slider', { name });
const len = async () => +(await knob().getAttribute('aria-valuemax'));
const now = async () => +(await knob().getAttribute('aria-valuenow'));
const shot = (n) => page.screenshot({ path: join(out, `${browser}-${n}.png`) });
const near = (a, b, d, s) => assert.ok(Math.abs(a - b) <= d, `${s}: ${a}, harusnya sekitar ${b}`);
const recordFor = async (name, ms) => {
  await btn(name).click();
  await page.getByText('Merekam').waitFor();
  await page.waitForTimeout(ms);
};

try {
  await page.goto(url);
  await btn('Rekam').waitFor();
  await page.waitForTimeout(500);
  await shot('1-siap');

  await recordFor('Rekam', 4000);
  await shot('2-merekam');
  await btn('Jeda').click();
  await knob().waitFor();
  near(await len(), 4, 0.7, 'durasi rekaman pertama');
  near(await now(), await len(), 0.01, 'garis di akhir');
  ok('rekam lalu jeda');

  await knob().press('Home');
  await knob().press('Shift+ArrowRight');
  await knob().press('Shift+ArrowRight');
  await btn('Lanjut dari 00:02').waitFor();
  await page.waitForTimeout(300);
  await shot('3-jeda');
  await recordFor('Lanjut dari 00:02', 3000);
  await btn('Jeda').click();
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

  await btn('Tandai').click();
  await knob('Akhir bagian').press('ArrowLeft');
  await shot('4-tandai');
  await page.getByRole('button', { name: /^Buang/ }).click();
  await knob().waitFor();
  const cut = await len();
  near(cut, joined - 2.9, 0.05, 'durasi sesudah buang');
  await btn('Urungkan').click();
  await page.waitForFunction((n) => +document.querySelector('[aria-label=Posisi]')?.ariaValueMax > n, cut + 1);
  near(await len(), joined, 0.01, 'durasi sesudah urungkan');
  ok('buang dan urungkan');

  await btn('Simpan').click();
  await shot('5-simpan');
  await page.getByLabel('Nama').fill('uji: coba');
  const wait = page.waitForEvent('download');
  await page.locator('dialog[open]').getByRole('button', { name: 'Simpan' }).click();
  const dl = await wait;
  assert.equal(dl.suggestedFilename(), 'uji- coba.mp4');
  await dl.saveAs(join(out, `${browser}.mp4`));
  console.log(`[${browser}] durasi ${joined}`);
  ok('simpan MP4');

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
  await knob().press('Shift+ArrowLeft');
  await page.waitForTimeout(400);
  await shot('6-hp-jeda');
  const wide = await page.evaluate(() => document.documentElement.scrollWidth);
  assert.ok(wide <= 390, `melebar di HP: ${wide}`);
  await recordFor(/^Lanjut/, 800);
  await shot('7-hp-merekam');
  await btn('Jeda').click();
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
