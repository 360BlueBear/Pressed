#!/usr/bin/env bash
# Runs on the emulator: installs the app and tests, runs them, collects screenshots.
set -u
adb shell rm -rf /data/local/tmp/pressed-shots
./gradlew connectedDebugAndroidTest --stacktrace
status=$?
mkdir -p shots
adb pull /data/local/tmp/pressed-shots/. shots/ || true
adb logcat -d -t 3000 > logcat.txt || true
exit $status
