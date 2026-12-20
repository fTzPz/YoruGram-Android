#!/usr/bin/env bash
# Build the standalone universal debug APK on an authorized Linux/WSL machine.
set -euo pipefail
umask 077
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"
[[ "$(uname -s)" == Linux ]] || { echo "Use Linux or WSL with a Linux Android SDK." >&2; exit 2; }
for cmd in git python3 curl openssl sha256sum; do
    command -v "$cmd" >/dev/null || { echo "Missing tool: $cmd" >&2; exit 2; }
done
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
keytool_bin="${JAVA_HOME:+$JAVA_HOME/bin/}keytool"
"$java_bin" -version
command -v "$keytool_bin" >/dev/null || { echo "A complete JDK 17 is required." >&2; exit 2; }
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$sdk" && -f "$sdk/platforms/android-36/android.jar" && -x "$sdk/build-tools/36.0.0/aapt2" && -x "$sdk/build-tools/36.0.0/apksigner" && -x "$sdk/build-tools/36.0.0/zipalign" ]] || {
    echo "Install Linux Android SDK platforms;android-36 and build-tools;36.0.0, then set ANDROID_HOME." >&2
    exit 2
}
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
export ARIVPN_EXPERIMENTAL_ALWAYS_ON=0 ARIVPN_ABI=universal
git diff --quiet && git diff --cached --quiet || { echo "Commit tracked source changes before building." >&2; exit 2; }
commit=$(git rev-parse HEAD)
version=$(python3 - <<'PY'
from pathlib import Path
import re
s=Path("client/app/build.gradle").read_text()
m=re.findall(r"^\s*versionName '([0-9]+\.[0-9]+\.[0-9]+)'$",s,re.M)
if len(m)!=1: raise SystemExit("Unexpected version")
print(m[0])
PY
)
out="$root/artifacts/arivpn-android-$version-$commit"
[[ ! -e "$out" ]] || { echo "Output already exists; preserve or move it before retrying." >&2; exit 2; }
cd client
bash bootstrap.sh
bash gradlew --no-daemon :app:assembleDebug
cd "$root"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/com.google.code.gson/gson/2.11.0"
gson=$(find "$cache" -type f -name gson-2.11.0.jar -print -quit)
[[ -f "$gson" ]] || { echo "Pinned Gson dependency missing." >&2; exit 2; }
ARIVPN_HTTPS_TEST=1 bash client/tests/run.sh "$gson"
cert=$("$keytool_bin" -exportcert -keystore "${ARIVPN_DEBUG_KEYSTORE:-client/.deps/debug.keystore}" -storepass android -alias androiddebugkey | sha256sum | cut -d' ' -f1)
mkdir -p "$root/artifacts"
stage=$(mktemp -d "$root/artifacts/.arivpn-build.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
apk="AriVPN-Android-$version-universal-debug.apk"
cp client/app/build/outputs/apk/debug/app-debug.apk "$stage/$apk"
python3 client/tests/verify-apk.py "$stage/$apk" --build-tools "$sdk/build-tools/36.0.0" --project-commit "$commit" --expected-certificate "$cert" --version "$version-debug" --package app.arigram.vpn.lab024 --version-code 14 > "$stage/manifest.json"
git archive --format=zip --output="$stage/AriVPN-Android-source.zip" "$commit" -- LICENSE client .github/workflows/arivpn-candidate.yml
(cd "$stage" && sha256sum "$apk" AriVPN-Android-source.zip manifest.json > SHA256SUMS)
# Publish only after every check has succeeded.
mv -T -- "$stage" "$out"
trap - EXIT
printf 'Verified candidate (not device-tested): %s/%s\n' "$out" "$apk"
