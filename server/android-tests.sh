#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
fixture=$(mktemp -d)
port=""
pid=""
adb_tool="${ANDROID_HOME:+$ANDROID_HOME/platform-tools/}adb"
cleanup() {
  if [[ -n "$port" ]]; then "$adb_tool" reverse --remove "tcp:$port" >/dev/null 2>&1 || true; fi
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; fi
  rm -rf "$fixture"
}
trap cleanup EXIT

openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=localhost \
  -addext 'subjectAltName=IP:127.0.0.1' -addext 'basicConstraints=critical,CA:TRUE' \
  -keyout "$fixture/key.pem" -out "$fixture/cert.pem" 2>/dev/null
python3 server/relay_fixture.py "$fixture" >"$fixture/relay.log" 2>&1 &
pid=$!
for _ in $(seq 1 30); do
  [[ -s "$fixture/port" ]] && break
  sleep 1
done
if [[ ! -s "$fixture/port" ]]; then cat "$fixture/relay.log"; exit 1; fi
port=$(cat "$fixture/port")
code=$(cat "$fixture/code")
cert=$(openssl x509 -in "$fixture/cert.pem" -outform DER | base64 -w0)
"$adb_tool" reverse "tcp:$port" "tcp:$port"
url="https://127.0.0.1:$port"

if [[ "${1:-}" == "--installed" ]]; then
  "$adb_tool" shell am instrument -w \
    -e class com.medicinecare.app.ArchiveRelayAndroidTest \
    -e relayUrl "$url" -e relayPublishCode "$code" -e relayTestCertificate "$cert" \
    com.medicinecare.app.test/androidx.test.runner.AndroidJUnitRunner | tee "$fixture/result"
  grep -q 'OK (1 test)' "$fixture/result"
else
  classes="com.medicinecare.app.TapFeedbackTest,com.medicinecare.app.AdminModeTest,com.medicinecare.app.AlarmDismissalTest"
  classes="$classes,com.medicinecare.app.PhotoViewerTest,com.medicinecare.app.PhotoExportTest,com.medicinecare.app.MedicineManagementTest"
  classes="$classes,com.medicinecare.app.HomePhotoAndForecastTest,com.medicinecare.app.SharedArchiveTest,com.medicinecare.app.SharedArchiveUiTest"
  classes="$classes,com.medicinecare.app.ArchiveRelayAndroidTest,com.medicinecare.app.PreparationUiTest"
  ./gradlew --no-daemon connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=$classes" \
    "-Pandroid.testInstrumentationRunnerArguments.relayUrl=$url" \
    "-Pandroid.testInstrumentationRunnerArguments.relayPublishCode=$code" \
    "-Pandroid.testInstrumentationRunnerArguments.relayTestCertificate=$cert"
fi
