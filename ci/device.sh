#!/usr/bin/env bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux ]]
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image='system-images;android-34;google_apis;x86_64'
sudo apt-get update -qq
sudo apt-get install -y --no-install-recommends wireguard-tools acl
sudo setfacl -m "u:$USER:rw" /dev/kvm
sdkmanager --install "emulator" "$image" > "$RUNNER_TEMP/sdk-setup.log"
echo no | avdmanager create avd --force --name voidly-ci --package "$image"
emulator -avd voidly-ci -no-window -no-boot-anim -no-audio -no-snapshot -gpu swiftshader_indirect -cores 2 -memory 2048 > "$RUNNER_TEMP/emulator.log" 2>&1 &
trap 'adb emu kill || true' EXIT
timeout 240 adb wait-for-device
for _ in {1..120}; do
  if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then
    bash ci/emulator.sh
    exit 0
  fi
  sleep 2
done
tail -30 "$RUNNER_TEMP/emulator.log"
exit 1
