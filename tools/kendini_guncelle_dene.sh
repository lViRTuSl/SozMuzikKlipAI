#!/usr/bin/env bash
# Açık bir sanal cihazda: eski numaralı kopya, GitHub'daki son sürümü kendisi indirip kurulum ekranını açıyor mu?
# Kullanım: tools/kendini_guncelle_dene.sh paket.adi eski.apk
set -euo pipefail
P="$1"; mkdir -p ekran
surum() { adb shell dumpsys package "$P" | grep -m1 -o 'versionName=[^ ]*' | tr -d '\r' | cut -d= -f2; }
ekran() { adb exec-out screencap -p > "ekran/$1.png" || true; }
# Ekrandaki düğmeye yazısından dokunur
dokun() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1 || return 1
  local b; b=$(adb shell cat /sdcard/u.xml | tr '>' '\n' | grep -E "text=\"($1)\"" | grep -oE 'bounds="[^"]*"' | head -1 | grep -oE '[0-9]+' | tr '\n' ' ') || return 1
  [ -n "$b" ] || return 1; set -- $b; adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); }
adb install -r "$2" >/dev/null
adb shell pm grant "$P" android.permission.POST_NOTIFICATIONS || true
adb shell monkey -p "$P" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
ILK=$(surum); sleep 45; ekran 1-kart
# İzin yokken kurulum ekranı kendiliğinden açılmaz, kartta "Kur" bekler.
adb shell appops set "$P" REQUEST_INSTALL_PACKAGES allow
adb shell am force-stop "$P"; adb shell monkey -p "$P" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
for i in $(seq 1 12); do sleep 5; dokun "Update|Install|UPDATE|INSTALL" && break; done
ekran 2-kurulum
for i in $(seq 1 12); do sleep 5; [ "$(surum)" != "$ILK" ] && break; done
ekran 3-sonuc; SON=$(surum)
adb logcat -d -b crash | grep "Process: $P" && { echo "::error::uygulama kapandı"; exit 1; }
[ "$SON" != "$ILK" ] || { echo "::error::kendini güncelleyemedi ($ILK)"; exit 1; }
echo "::notice::Kendini güncelleme TAMAM: $ILK > $SON"
