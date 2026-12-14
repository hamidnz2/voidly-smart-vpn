#!/usr/bin/env bash
# Run only on a fresh hosted CI VM and its disposable emulator.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
runner=com.voidlysmart.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.voidlysmart.DeviceTest "$runner" | tee "$RUNNER_TEMP/native.txt"
grep -q 'OK (2 tests)' "$RUNNER_TEMP/native.txt"
# Test-only equivalent of user consent on this isolated emulator.
adb shell appops set com.voidlysmart ACTIVATE_VPN allow
sudo ip link add dev vsmtest type wireguard
trap 'sudo ip link del dev vsmtest' EXIT
sudo ip address add 192.0.2.1/30 dev vsmtest
wg genkey | sudo wg set vsmtest listen-port 50128 private-key /dev/stdin
sudo ip link set vsmtest up
python3 -u - <<'PY' &
import socket
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.bind(("192.0.2.1", 50129))
while True:
    data, addr = s.recvfrom(128)
    if addr[0] == "192.0.2.2":
        s.sendto(data, addr)
PY
echo_pid=$!
trap 'kill "$echo_pid" || true; sudo ip link del dev vsmtest' EXIT
server=$(sudo wg show vsmtest public-key)
adb shell am instrument -w -e class com.voidlysmart.HandshakeTest -e peer "$server" "$runner" > "$RUNNER_TEMP/peer.txt" &
pid=$!
for _ in {1..120}; do
    client=$(adb shell run-as com.voidlysmart cat files/ci-client.pub 2>/dev/null | tr -d '\r\n' || true)
    if [[ "$client" =~ ^[a-zA-Z0-9+/]{43}=$ ]]; then
        sudo wg set vsmtest peer "$client" allowed-ips 192.0.2.2/32
        break
    fi
    sleep .25
done
wait "$pid"
# Report only test milestones and bounded error codes. Never echo arbitrary native errors.
grep -Eo '(Starting (WireGuard|AmneziaWG)|(AmneziaWG|WireGuard) (handshake and UDP echo verified|stopped)|Process crashed|OK \(1 test\)|[A-Za-z0-9_.]+(Error|Exception)|[a-zA-Z]+\.kt:[0-9]+|session [A-Za-z]+|[A-Z]+(_[A-Z]+)+)' "$RUNNER_TEMP/peer.txt" || true
if ! grep -q 'OK (1 test)' "$RUNNER_TEMP/peer.txt"; then
    sleep 4
    adb shell dumpsys activity exit-info com.voidlysmart | grep -Eo 'reason=[0-9]+|status=[0-9]+' | head -8 || true
    adb logcat -d -b main -b system -b crash -v raw | grep -Eo 'lib(am|wg)-go\.so|Fatal signal [0-9]+|panic: runtime error|SIG(SEGV|ABRT|KILL|BUS)|[a-zA-Z]+\.go:[0-9]+' | tail -25 || true
fi
grep -q 'OK (1 test)' "$RUNNER_TEMP/peer.txt"
