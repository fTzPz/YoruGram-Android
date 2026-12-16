#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
umask 077
[[ ! -L "$root/.deps" ]] || { echo "Refusing a linked dependency directory." >&2; exit 2; }
mkdir -p "$root/.deps"
archive="$root/.deps/libxray-android-v26.11.9.zip"
if [[ ! -f "$root/.deps/libXray.aar" ]]; then
    curl --fail --location --silent --show-error --max-time 300 \
        https://github.com/XTLS/libXray/releases/download/v26.11.9/libxray-android.zip --output "$archive"
fi
python3 - "$root/.deps" <<'PY'
from pathlib import Path
import hashlib, sys, zipfile
path=Path(sys.argv[1]); archive=path/'libxray-android-v26.11.9.zip'; aar=path/'libXray.aar'
if not aar.exists():
    if hashlib.sha256(archive.read_bytes()).hexdigest()!='1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48':
        raise SystemExit('Official libXray archive checksum mismatch')
    with zipfile.ZipFile(archive) as z: aar.write_bytes(z.read('libxray-android/libXray.aar'))
if hashlib.sha256(aar.read_bytes()).hexdigest()!='4ddb0608ffee6e642ab9cda056c37df0b420a6b1e2be7292de33a1a3f3ca7a9a':
    raise SystemExit('Official libXray AAR checksum mismatch')
print('Official libXray v26.11.9 AAR verified.')
PY
if [[ "${1:-}" == "--dependencies-only" ]]; then exit 0; fi
key="${ARIVPN_DEBUG_KEYSTORE:-$root/.deps/debug.keystore}"
if [[ "$key" != /* || -L "$key" ]]; then
    echo "Use an absolute path to a private regular debug keystore." >&2; exit 2
fi
if [[ ! -e "$key" ]]; then
    # Stage in a private directory and never replace an existing signing key.
    parent=$(dirname -- "$key")
    mkdir -p -- "$parent"
    temp=$(mktemp -d -- "$parent/.ari-key.XXXXXXXX")
    trap 'rm -rf -- "$temp"' EXIT
    "${JAVA_HOME:+$JAVA_HOME/bin/}keytool" -genkeypair \
        -keystore "$temp/debug.keystore" -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 3650 \
        -dname 'CN=AriVPN Local Debug' >/dev/null 2>&1
    chmod 600 "$temp/debug.keystore"
    ln -T -- "$temp/debug.keystore" "$key"
fi
[[ -f "$key" && -O "$key" && "$(stat -c %a -- "$key")" =~ ^[46]00$ ]] || {
    echo 'Expected a private owner-only keystore. Check ownership and mode 600.' >&2; exit 2;
}
echo 'Local debug signing key is ready; it is not a release key.'
