# RekamCut untuk Android

Rekam video, jeda, lalu lanjut atau rekam ulang dari menit mana pun. Rekaman baru dan video dari galeri bisa disisipkan di tengah atau mengganti satu bagian. Bagian yang salah bisa dibuang. Mikrofonnya bisa dipilih dan dicek dulu. Menyimpan tetap jalan saat aplikasi lain dibuka. Untuk presentasi, layar direkam bersama muka dan penunjuk yang letaknya bisa diatur. Semua berjalan di ponsel, tanpa internet.

Butuh Android 8 ke atas.

## Pasang

1. Buka [hasil build Android](https://github.com/atiohaidar/rekam-cut-rekam/actions/workflows/android.yml), pilih yang centang hijau. Kamu perlu masuk ke GitHub.
2. Unduh `RekamCut-debug` di bagian Artifacts, lalu buka zip-nya.
3. Buka `app-debug.apk` di ponsel dan izinkan pemasangan dari sumber itu.

Ini versi uji. Tiap build punya tanda tangan berbeda, jadi versi baru minta versi lama dicopot dulu. **Mencopot aplikasi menghapus rekaman di dalamnya. Simpan dulu ke galeri.**

## Build sendiri

Butuh JDK 17 dan Android SDK 36.

```sh
cd android
./gradlew assembleDebug        # hasil di app/build/outputs/apk/debug/
./gradlew installDebug         # langsung pasang ke ponsel yang tersambung
./gradlew testDebugUnitTest lintDebug
```

Tes di emulator atau ponsel uji (**menghapus rekaman RekamCut di perangkat itu**):

```sh
./gradlew assembleDebug assembleDebugAndroidTest && ./uji-emulator.sh
```

## Cara kerja

- `data/Timeline.kt` menyimpan potongan sebagai daftar `{klip, awal, akhir}`. Video asli tidak pernah diubah.
- `data/Project.kt` menyimpan proyek setelah tiap perubahan. Rekaman yang masih dipakai garis waktu atau Urungkan tidak pernah dihapus.
- `media/TakeFile.kt` menulis rekaman dengan jurnal di sampingnya. Kalau aplikasi mati, indeks videonya disusun lagi dari jurnal itu.
- `media/Exporter.kt` menggabungkan. Gambar disalin kalau formatnya sama, dan dikodekan ulang kalau berbeda. Suara selalu dikodekan ulang supaya sambungannya halus.
- `camera/CameraController.kt` memakai CameraX. `media/TakeMuxer.kt` menempel ke bagian dalam CameraX, jadi periksa kelas itu saat menaikkan versinya.

Lisensi font (OFL) ada di `app/src/main/assets/lisensi/`.
