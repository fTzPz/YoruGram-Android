#!/usr/bin/env bash
# Run from a clean AriVPN project root on Linux. Signing password is read by apksigner.
set -euo pipefail
umask 077
if [[ $# != 5 || ! -d client/app ]]; then
 echo 'Usage: bash sign-vpn.sh universal|arm64-v8a|armeabi-v7a /private/store alias SHA256 NEW_OUTPUT_DIR' >&2
 exit 2
fi
abi=$1
case "$abi" in universal) label=Universal;; arm64-v8a) label=ARM64;; armeabi-v7a) label=ARMv7;; *) exit 2;; esac
key=$(realpath -e "$2")
alias_name=$3
fingerprint=$4
dest=$(realpath -m "$5")
[[ "$fingerprint" =~ ^[0-9a-f]{64}$ && -n "$alias_name" && -O "$key" && -f "$key" && "$(stat -c %a "$key")" =~ ^[46]00$ && "$key" != "$(pwd -P)"/* && ! -e "$dest" && ! -L "$5" ]] || { echo 'Check private keystore outside project (0600), SHA-256, alias and new output directory.' >&2; exit 2; }
bt="${ANDROID_HOME:?}/build-tools/36.0.0"
opts=(--no-daemon --max-workers=3)
if [[ -n "${ARIVPN_MAVEN_LOCAL:-}" ]]; then
 python3 "${ARIVPN_LIB:?}/prepare-local.py" "$ARIVPN_MAVEN_LOCAL" "$PWD/client" --check
 python3 "$(dirname "$(realpath "$0")")/release-extra.py" "$ARIVPN_MAVEN_LOCAL" --check
 opts+=(--offline -I "$ARIVPN_LIB/maven-offline.gradle")
fi
export ARIVPN_RELEASE_CERT_SHA256="$fingerprint" ARIVPN_ABI="$abi" ARIVPN_EXPERIMENTAL_ALWAYS_ON=0
cd client
bash bootstrap.sh --dependencies-only
manifest() {
 { find app/src core/src gradle/wrapper -type f -print0
   printf '%s\0' app/build.gradle build.gradle gradle.properties settings.gradle gradlew
 } | LC_ALL=C sort -z | xargs -0 sha256sum
}
mkdir -p "$(dirname "$dest")"
stage=$(mktemp -d "$(dirname "$dest")/.candidate-XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
manifest > "$stage/Source-SHA256SUMS.txt"
sha=$(sha256sum "$stage/Source-SHA256SUMS.txt" | cut -d' ' -f1)
bash gradlew "${opts[@]}" :app:assembleRelease </dev/null
manifest | cmp "$stage/Source-SHA256SUMS.txt" -
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
"$bt/zipalign" -c -P 16 4 "$unsigned"
"$bt/aapt2" dump badging "$unsigned" > "$stage/metadata.txt"
if grep -q '^application-debuggable' "$stage/metadata.txt"; then echo 'Refusing debuggable APK' >&2; exit 1; fi
grep -Fq "name='app.arigram.vpn' versionCode='13' versionName='0.2.3'" "$stage/metadata.txt"
name=AriVPN-0.2.3-$label-Candidate.apk
"$bt/apksigner" sign --ks "$key" --ks-key-alias "$alias_name" --v4-signing-enabled false --out "$stage/$name" "$unsigned"
python3 tests/verify-apk.py "$stage/$name" --build-tools "$bt" --expected-certificate "$fingerprint" --source-sha256 "$sha" --abi "$abi" --package app.arigram.vpn --version 0.2.3 --version-code 13 > "$stage/manifest.json"
(cd "$stage" && sha256sum *.apk manifest.json metadata.txt Source-SHA256SUMS.txt > SHA256SUMS.txt)
mv -T -n "$stage" "$dest"
[[ ! -e "$stage" ]] || exit 1
trap - EXIT
echo 'Candidate verified locally. Device tests and release approval outstanding.'
