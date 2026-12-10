#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
    echo "Usage: bash tests/run.sh CLIENT_TREE TUNNEL_AAR" >&2
    exit 2
fi

test_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
client_sources="$1/TMessagesProj/src/main/java/org/telegram/ui"
python3 - "$1/TMessagesProj/src/main/res" <<'PY'
from pathlib import Path
import sys
from xml.etree import ElementTree

resources = Path(sys.argv[1])
required = {
    "arigram_shield", "arigram_shield_intro", "arigram_shield_status_active",
    "arigram_shield_status_partial", "arigram_shield_status_planned",
    "arigram_shield_message_title", "arigram_shield_link_title",
    "arigram_shield_sessions_title", "arigram_shield_qr_title",
    "arigram_shield_image_title", "arigram_shield_file_title",
    "arigram_shield_network_title", "arigram_shield_disclaimer",
}
for language in ("values", "values-ru"):
    root = ElementTree.parse(resources / language / "arigram.xml").getroot()
    names = {node.attrib.get("name") for node in root.findall("string")}
    missing = required - names
    if missing:
        raise SystemExit(f"{language} missing AriShield strings: {sorted(missing)}")
PY
android_jar="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_SDK_ROOT}}/platforms/android-36/android.jar"
output=$(mktemp -d)
trap 'rm -rf -- "$output"' EXIT

unzip -p "$2" classes.jar > "$output/tunnel.jar"
classpath="$output/tunnel.jar:$android_jar"
javac -cp "$classpath" -d "$output" \
    "$client_sources/AriVpnProfile.java" "$client_sources/AriVpnHandshake.java" \
    "$client_sources/AriGuardLink.java" \
    "$client_sources/AriGuardMessage.java" "$client_sources/AriModeration.java" \
    "$test_dir/AriVpnProfileTest.java" "$test_dir/AriVpnHandshakeTest.java" \
    "$test_dir/AriGuardLinkTest.java" \
    "$test_dir/AriGuardMessageTest.java" "$test_dir/AriShieldVectorTest.java" "$test_dir/AriModerationTest.java"
java -cp "$output:$classpath" org.telegram.ui.AriVpnProfileTest
java -cp "$output:$classpath" org.telegram.ui.AriVpnHandshakeTest
java -cp "$output:$classpath" org.telegram.ui.AriGuardLinkTest
java -cp "$output:$classpath" org.telegram.ui.AriGuardMessageTest
java -cp "$output:$classpath" org.telegram.ui.AriShieldVectorTest "$test_dir/../docs/ARISHIELD_TEST_VECTORS.tsv"
java -cp "$output:$classpath" org.telegram.ui.AriModerationTest
