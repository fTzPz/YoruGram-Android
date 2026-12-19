#!/usr/bin/env bash
set -euo pipefail
if [[ $# != 1 ]]; then
    echo 'Usage: bash client/tests/run.sh GSON_2_11_0_JAR' >&2
    exit 2
fi
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
output=$(mktemp -d)
trap 'rm -rf -- "$output"' EXIT
umask 077
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
"$java_bin" com.sun.tools.javac.Main -source 17 -target 17 -cp "$1" -d "$output/classes" \
    "$root"/core/src/main/java/app/arigram/vpn/*.java "$root/tests/VpnCoreTest.java" "$root/tests/VpnRoutingTest.java" "$root/tests/VpnAutoConnectTest.java" "$root/tests/VpnPathHealthTest.java" "$root/tests/VpnSmartConnectTest.java" "$root/tests/VpnControlEpochTest.java" "$root/tests/NativeCloudTest.java"
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.VpnCoreTest "$output"
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.VpnRoutingTest
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.VpnAutoConnectTest
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.VpnPathHealthTest
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.VpnSmartConnectTest
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.VpnControlEpochTest
"$java_bin" -cp "$output/classes:$1" app.arigram.vpn.NativeCloudTest
if [[ -n "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" ]]; then
    android_jar="${ANDROID_SDK_ROOT:-$ANDROID_HOME}/platforms/android-36/android.jar"
    "$java_bin" com.sun.tools.javac.Main -source 17 -target 17 -cp "$output/classes:$android_jar" \
        -d "$output/classes" "$root/app/src/main/java/app/arigram/vpn/VpnSubscriptionStore.java" \
        "$root/tests/VpnStoreCryptoTest.java"
    "$java_bin" -cp "$output/classes:$android_jar" app.arigram.vpn.VpnStoreCryptoTest
    "$java_bin" com.sun.tools.javac.Main -source 17 -target 17 -cp "$output/classes:$android_jar:$1" \
        -d "$output/classes" "$root/app/src/main/java/app/arigram/vpn/NativeVpnAccount.java" \
        "$root/tests/NativeVpnAccountTest.java"
    "$java_bin" -cp "$output/classes:$android_jar:$1" app.arigram.vpn.NativeVpnAccountTest
fi
if [[ -n "${WIREGUARD_AAR:-}" ]]; then
    android_jar="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_SDK_ROOT}}/platforms/android-36/android.jar"
    unzip -p "$WIREGUARD_AAR" classes.jar > "$output/tunnel.jar"
    "$java_bin" com.sun.tools.javac.Main -source 17 -target 17 -cp "$output/classes:$output/tunnel.jar:$android_jar" \
        -d "$output/classes" "$root/app/src/main/java/app/arigram/vpn/WireGuardProfile.java" "$root/tests/WireGuardProfileTest.java"
    "$java_bin" -cp "$output/classes:$output/tunnel.jar:$android_jar" app.arigram.vpn.WireGuardProfileTest
fi
if [[ "${ARIVPN_HTTPS_TEST:-0}" == 1 ]]; then
    # Real TLS on an ephemeral loopback port; production URL policy still requires HTTPS 443.
    openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=subscription.arigram.test' \
        -addext 'subjectAltName=DNS:subscription.arigram.test' \
        -keyout "$output/test.key" -out "$output/test.crt" >/dev/null 2>&1
    openssl pkcs12 -export -inkey "$output/test.key" -in "$output/test.crt" \
        -out "$output/test.p12" -passout pass:fixture >/dev/null 2>&1
    printf '%s\n' '127.0.0.1 subscription.arigram.test wrong.arigram.test' > "$output/hosts"
    "$java_bin" com.sun.tools.javac.Main -source 17 -target 17 --add-modules jdk.httpserver \
        -cp "$output/classes:$1" -d "$output/classes" "$root/tests/VpnHttpsTest.java" "$root/tests/VpnPairingHttpsTest.java" "$root/tests/VpnPathHttpsTest.java"
    "$java_bin" --add-modules jdk.httpserver -Djdk.net.hosts.file="$output/hosts" \
        -cp "$output/classes:$1" app.arigram.vpn.VpnHttpsTest "$output/test.p12"
    "$java_bin" --add-modules jdk.httpserver -Djdk.net.hosts.file="$output/hosts" \
        -cp "$output/classes:$1" app.arigram.vpn.VpnPairingHttpsTest "$output/test.p12"
    "$java_bin" --add-modules jdk.httpserver -Djdk.net.hosts.file="$output/hosts" \
        -cp "$output/classes:$1" app.arigram.vpn.VpnPathHttpsTest "$output/test.p12"
fi
if [[ -n "${XRAY_BIN:-}" ]]; then
    python3 - "$XRAY_BIN" "$output" <<'PY'
from pathlib import Path
import hashlib, subprocess, sys
binary=Path(sys.argv[1])
expected='e87bce586acdb9136aa5b1f1d9c8db9f1ea1d145b6d86368c7f6f662f9f6a66d'
if hashlib.sha256(binary.read_bytes()).hexdigest()!=expected:
    raise SystemExit('Pinned Xray executable hash mismatch')
version=subprocess.run([str(binary),'version'],capture_output=True,text=True,timeout=5,check=True)
if not version.stdout.startswith('Xray 26.11.9 '):
    raise SystemExit('Pinned Xray version mismatch')
for name in ['socks.json', 'split.json']:
    result=subprocess.run([str(binary),'run','-test','-config',str(Path(sys.argv[2])/name)],capture_output=True,timeout=10)
    if result.returncode: raise SystemExit('Generated '+name+' rejected by pinned Xray (details redacted)')
    print('Pinned Xray 26.11.9 config validation passed: '+name+' (no Android runtime/datapath claim)')
print('Android TUN config is covered by structural tests; actual Android TUN requires device validation.')
PY
fi
