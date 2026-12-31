# RekamCut

Rekam video, jeda, lalu lanjut atau rekam ulang dari menit mana pun. Rekaman baru dan video lain bisa disisipkan di tengah atau mengganti satu bagian. Mikrofonnya bisa dipilih dan dicek dulu. Untuk presentasi, layar direkam bersama muka yang letaknya bisa diatur. Semua berjalan di browser. Rekaman tidak dikirim ke mana-mana.

```sh
npm install
npm run dev       # jalankan di komputer
npm run build     # hasil di dist/
npm test          # tes logika garis waktu
npm run check     # periksa tipe
npm run test:e2e  # uji alur penuh di Edge (jalankan build dulu)
```

Kamera hanya bisa dipakai lewat `localhost` atau HTTPS.

## Cara kerja

- `recorder.ts` merekam ke MP4 terpecah. Tiap detik langsung masuk IndexedDB, jadi rekaman selamat walau halaman mati.
- `timeline.ts` menyimpan potongan sebagai daftar `{clip, in, out}`. Video asli tidak pernah diubah, jadi semua bisa diurungkan.
- `present.ts` menggabungkan layar, muka, dan penunjuk jadi satu gambar. Tata letaknya dihitung di `layout.ts`.
- `player.ts` dan `export.ts` membaca klip lewat `media.ts` yang sama, jadi yang diputar sama dengan yang disimpan.
- Merekam dan menyimpan memakai WebCodecs lewat [Mediabunny](https://mediabunny.dev), tanpa FFmpeg.

Pintasan: `Spasi` mulai, jeda, dan putar. `R` rekam dari posisi garis. Panah kiri dan kanan geser 1 detik (`Shift` 0,1 detik). `Ctrl+Z` urungkan.

Versi lama ada di `lama/`.
