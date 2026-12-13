#!/usr/bin/env bash
set -euo pipefail
bash gradlew --no-daemon --console plain testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 "$apk"
mkdir -p artifacts
cp "$apk" artifacts/Voidly-Smart-VPN-debug.apk
(cd artifacts && sha256sum *.apk > SHA256SUMS.txt)
