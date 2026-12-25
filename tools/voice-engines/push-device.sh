#!/usr/bin/env bash
# Install the voice programs and models on a connected phone running a
# LETHE userdebug build, where the image keeps them. Needs adb root.
set -euo pipefail

cd "$(dirname "$0")"
[[ -d dist/android/voice ]] || { echo "Run build-android.sh first" >&2; exit 1; }

adb root
adb wait-for-device
adb remount
for f in dist/android/bin/*; do
    name="$(basename "$f")"
    # A running program cannot be overwritten, only replaced.
    adb push "$f" "/system/bin/$name.new"
    adb shell "chmod 755 /system/bin/$name.new && mv /system/bin/$name.new /system/bin/$name"
done
# An installed image has no room left in /system for the models; keep them in
# /data and link to them.
adb shell mkdir -p /data/lethe/voice /system/extras/lethe
adb push dist/android/voice/. /data/lethe/voice/
adb shell 'rm -rf /system/extras/lethe/voice && ln -s /data/lethe/voice /system/extras/lethe/voice'
