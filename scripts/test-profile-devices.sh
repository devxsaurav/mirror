#!/usr/bin/env bash
# Run with a phone serial followed by a TV serial. Uses isolated library test APKs.
set -euo pipefail
cd "$(dirname "$0")/../android-app"
phone=${1:?Provide the phone serial}
tv=${2:?Provide the TV serial}
[[ "$phone" != "$tv" ]] || exit 2
./gradlew --max-workers=2 :core-data:assembleDebugAndroidTest :core-cast:assembleDebugAndroidTest
tmp=$(mktemp -d)
cleanup() {
    if [[ -n ${port:-} ]]; then adb -s "$phone" reverse --remove "tcp:$port" || true; fi
    if [[ -n ${bridge:-} ]]; then adb -s "$tv" forward --remove "tcp:$bridge" || true; fi
    rm -rf "$tmp"
}
trap cleanup EXIT
runner=androidx.test.runner.AndroidJUnitRunner
for serial in "$phone" "$tv"; do
    for module in core-data core-cast; do
        adb -s "$serial" install -r "$module/build/outputs/apk/androidTest/debug/$module-debug-androidTest.apk"
    done
    adb -s "$serial" shell am instrument -w -r "com.personal.mirror.core.data.test/$runner" | tee "$tmp/data"
    grep -q 'OK (1 test)' "$tmp/data"
done
cast=com.personal.mirror.core.cast.test/$runner
testClass=com.personal.mirror.cast.CastDeviceTest
adb -s "$tv" shell am instrument -w -r -e class "$testClass#receiver" -e role receiver "$cast" > "$tmp/receiver" &
pid=$!
for _ in {1..120}; do
    if grep -q 'receiver=' "$tmp/receiver"; then break; fi
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.5
done
read -r remote pin < <(sed -n 's/^INSTRUMENTATION_STATUS: receiver=//p' "$tmp/receiver" | tr -d '\r')
bridge=$(adb -s "$tv" forward tcp:0 "tcp:$remote")
port=$(adb -s "$phone" reverse tcp:0 "tcp:$bridge")
adb -s "$phone" shell am instrument -w -r -e class "$testClass#sender" -e role sender -e port "$port" -e pin "$pin" "$cast" | tee "$tmp/sender"
wait "$pid"
grep -q 'OK (1 test)' "$tmp/sender"
grep -q 'OK (1 test)' "$tmp/receiver"
echo "Pairing, play, session ownership, history privacy and stop passed."
