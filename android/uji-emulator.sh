#!/usr/bin/env bash
# Menjalankan tes di emulator atau ponsel yang tersambung, lalu mengambil gambar layarnya.
# Tidak lewat connectedAndroidTest karena tugas itu mencopot aplikasi sebelum gambarnya sempat diambil.
set -uo pipefail
cd "$(dirname "$0")"
app=io.github.atiohaidar.rekamcut
mkdir -p hasil-uji
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
# Aplikasi bawaan emulator sering macet saat baru menyala, dan dialognya menutupi gambar layar.
adb shell settings put global hide_error_dialogs 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1 || true
adb logcat -c
adb shell am instrument -w -r $app.test/androidx.test.runner.AndroidJUnitRunner > hasil-uji/mentah.txt 2>&1
adb logcat -d > hasil-uji/logcat.txt
adb pull /sdcard/Android/data/$app/files/gambar hasil-uji/ || true
grep -E 'INSTRUMENTATION_STATUS: (class|test|stack)|STATUS_CODE|^OK|^FAILURES|Tests run|shortMsg' hasil-uji/mentah.txt | grep -v 'STATUS_CODE: 1$'
grep -E ' UJI ' hasil-uji/logcat.txt || true
grep -qE '^OK \(' hasil-uji/mentah.txt
