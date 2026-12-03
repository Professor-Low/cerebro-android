#!/usr/bin/env bash
# Runs DemoPairCheckTest on the booted emulator against the public demo server.
# The reviewer code comes from $DEMO_CODE_FILE (written from a secret) and is pushed to the device, never passed as an arg.
set -uo pipefail
PKG=life.cerebro.android
mkdir -p out/screens
adb wait-for-device
for i in $(seq 1 45); do
  adb shell ping -c 1 -W 2 1.1.1.1 >/dev/null 2>&1 && break
  sleep 2
done
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb push "$DEMO_CODE_FILE" /data/local/tmp/demo_code >/dev/null
rm -f "$DEMO_CODE_FILE"
adb logcat -c
adb shell am instrument -w -r -e demoServer "$DEMO_SERVER" -e class $PKG.DemoPairCheckTest \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner | tee out/instrument-demo.txt
status=0
grep -q '^OK (1 test)' out/instrument-demo.txt || status=1
adb shell rm -f /data/local/tmp/demo_code
adb pull /sdcard/Android/data/$PKG/files/screens/. out/screens/ || true
adb logcat -d -s DemoPairCheck:I > out/demo-log.txt || true
cat out/demo-log.txt
ls -la out/screens
exit $status
