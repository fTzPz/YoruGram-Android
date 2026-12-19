#!/usr/bin/env bash
# Build and verify three self-contained APKs. Works from a Git checkout or source ZIP.
set -euo pipefail
umask 077
export LC_ALL=C
if [[ $# != 1 || "$(uname -s)" != Linux ]]; then
    echo 'Usage on Linux or WSL2: bash client/build-variants.sh NEW_OUTPUT_DIRECTORY' >&2
    exit 2
fi
root=$(cd -- "$(dirname -- "$0")" && pwd)
out=$(realpath -m -- "$1")
[[ ! -e "$1" && ! -L "$1" && ! -e "$out" ]] || { echo 'Output already exists.' >&2; exit 2; }
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ "$sdk" == /* && -f "$sdk/platforms/android-36/android.jar" && -x "$sdk/build-tools/36.0.0/apksigner" ]] ||
    { echo 'Set ANDROID_HOME to a Linux SDK with Platform 36 and Build Tools 36.0.0.' >&2; exit 2; }
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk" ARIVPN_EXPERIMENTAL_ALWAYS_ON=0
cd "$root"
mkdir -p "$(dirname -- "$out")"
stage=$(mktemp -d -- "$(dirname -- "$out")/.arivpn-build.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT

source_manifest() {
    # Never include credentials, local.properties, profiles, Gradle caches or build outputs.
    { find app/src core/src gradle/wrapper -type f -print0
      printf '%s\0' app/build.gradle build.gradle gradle.properties settings.gradle gradlew
    } | sort -z | xargs -0 sha256sum
}
source_manifest > "$stage/Source-SHA256SUMS.txt"
source_sha=$(sha256sum "$stage/Source-SHA256SUMS.txt" | cut -d' ' -f1)
opts=(--max-workers=3)
if [[ -n "${ARIVPN_MAVEN_LOCAL:-}" ]]; then
    : "${ARIVPN_LIB:?Provide the absolute path of the unpacked AriVPN-Android-Libraries}"
    python3 "$ARIVPN_LIB/prepare-local.py" "$ARIVPN_MAVEN_LOCAL" "$root" --check
    opts+=(--offline -I "$ARIVPN_LIB/maven-offline.gradle")
fi
bash bootstrap.sh
cert=$("${JAVA_HOME:+$JAVA_HOME/bin/}keytool" -exportcert -keystore "${ARIVPN_DEBUG_KEYSTORE:-$root/.deps/debug.keystore}" \
    -storepass android -alias androiddebugkey | sha256sum | cut -d' ' -f1)
for pair in 'universal Universal' 'arm64-v8a ARM64' 'armeabi-v7a ARMv7'; do
    read -r abi label <<< "$pair"
    name="AriVPN-0.2.4-$label-Lab-Debug"
    ARIVPN_ABI="$abi" bash gradlew "${opts[@]}" :app:assembleDebug
    cp app/build/outputs/apk/debug/app-debug.apk "$stage/$name.apk"
    python3 tests/verify-apk.py "$stage/$name.apk" --build-tools "$sdk/build-tools/36.0.0" \
        --expected-certificate "$cert" --source-sha256 "$source_sha" --abi "$abi" \
        --package app.arigram.vpn.lab024 --version 0.2.4-debug --version-code 14 > "$stage/$name.json"
done
cache=${ARIVPN_MAVEN_LOCAL:-${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1}
gson=$(find "$cache" -type f -name gson-2.11.0.jar -print -quit)
wireguard=$(find "$cache" -type f -name tunnel-1.0.20260102.aar -print -quit)
echo "57928d6e5a6edeb2abd3770a8f95ba44dce45f3b23b7a9dc2b309c581552a78b  $gson" | sha256sum -c --status -
echo "2b9c16db026496123e4db695d26d03d1958a201096c7c4c89b21077dc70f3119  $wireguard" | sha256sum -c --status -
ARIVPN_HTTPS_TEST=1 WIREGUARD_AAR="$wireguard" bash tests/run.sh "$gson" | tee "$stage/tests.log"
source_manifest | cmp "$stage/Source-SHA256SUMS.txt" -
(cd "$stage" && sha256sum *.apk *.json tests.log Source-SHA256SUMS.txt > SHA256SUMS.txt)
mv -T -n -- "$stage" "$out"
[[ ! -d "$stage" ]] || { echo 'Output path changed during the build' >&2; exit 1; }
trap - EXIT
printf 'Verified Lab APKs (not device tested): %s\n' "$out"
