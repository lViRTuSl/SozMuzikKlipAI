#!/usr/bin/env bash
# Açık bir sanal cihazda dört adımlık akışı dener (AkisTest) ve ekran görüntülerini ekran/ klasörüne alır.
set -uo pipefail
P=com.virtus.sozklip; mkdir -p ekran
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
adb shell pm grant $P android.permission.POST_NOTIFICATIONS || true
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure show_ime_with_hard_keyboard 0
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee ekran/sonuc.txt
adb logcat -d | grep -E "AKIS|AndroidRuntime|FATAL" | tail -60 >> ekran/sonuc.txt
adb exec-out run-as $P true; adb pull /sdcard/Android/data/$P/files/ekran/. ekran/ || true
grep -q "^OK (" ekran/sonuc.txt
