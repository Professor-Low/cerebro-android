#!/usr/bin/env bash
# Usage: ci-emulator.sh [phone|tablet]
# Runs PairingFlowTest on the booted emulator against the host's mock servers, and collects screenshots + logs in out/.
set -uo pipefail
PKG=life.cerebro.android
mkdir -p out/screens
adb wait-for-device
# The first tests used to hit ENETUNREACH: wait until the host (10.0.2.2) answers from inside the emulator.
for i in $(seq 1 45); do
  adb shell 'echo > /dev/tcp/10.0.2.2/59100' 2>/dev/null && break
  adb shell ping -c 1 -W 2 10.0.2.2 >/dev/null 2>&1 && break
  sleep 2
done
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c

status=0
run() {   # run <mockServer> <deadServer|none> <shotPrefix> [extra am args...]  (adb shell drops empty args)
  local mock=$1 dead=$2 prefix=$3; shift 3
  adb shell am instrument -w -r -e mockServer "$mock" -e deadServer "$dead" -e shotPrefix "$prefix" "$@" \
    $PKG.test/androidx.test.runner.AndroidJUnitRunner | tee "out/instrument-$prefix.txt"
  grep -q '^OK (' "out/instrument-$prefix.txt" || status=1
  adb pull /sdcard/Android/data/$PKG/files/screens/. out/screens/ || true
}

if [ "${1:-phone}" = tablet ]; then
  run http://10.0.2.2:59100 none tablet -e class $PKG.PairingFlowTest#pairingFlowEndToEnd
else
  run http://10.0.2.2:59100 http://10.0.2.2:59101 cookie
  adb shell pm clear $PKG
  run http://10.0.2.2:59102 none localstorage -e class $PKG.PairingFlowTest#pairingFlowEndToEnd
fi

adb logcat -d > out/logcat.txt
ls -la out/screens
exit $status
