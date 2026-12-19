#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
    echo "Usage: bash tests/run.sh CLIENT_TREE TUNNEL_AAR ZXING_JAR" >&2
    exit 2
fi

test_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
client_sources="$1/TMessagesProj/src/main/java/org/telegram/ui"
python3 - "$1/TMessagesProj/src/main/res" "$client_sources" <<'PY'
from pathlib import Path
import re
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
for filename in ("AriShieldActivity.java", "CameraScanActivity.java"):
    source = (Path(sys.argv[2]) / filename).read_text(encoding="utf-8")
    required.update(re.findall(r"R\.string\.(arigram_shield_qr_\w+)", source))
for language in ("values", "values-ru"):
    root = ElementTree.parse(resources / language / "arigram.xml").getroot()
    names = {node.attrib.get("name") for node in root.findall("string")}
    missing = required - names
    if missing:
        raise SystemExit(f"{language} missing AriShield strings: {sorted(missing)}")
PY
android_sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_SDK_ROOT}}"
android_jar="$android_sdk/platforms/android-36/android.jar"
output=$(mktemp -d)
trap 'rm -rf -- "$output"' EXIT

for locale in values values-ru; do
    "$android_sdk/build-tools/36.0.0/aapt2" compile "$1/TMessagesProj/src/main/res/$locale/arigram.xml" -o "$output"
done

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

qr_classpath="$classpath:$output:$3"
javac -cp "$qr_classpath" -d "$output" \
    "$client_sources/AriShieldQr.java" "$client_sources/AriShieldQrImage.java" \
    "$test_dir/AriShieldQrTest.java"
java -Djava.awt.headless=true -cp "$qr_classpath" org.telegram.ui.AriShieldQrTest

javac -d "$output" "$client_sources"/{LocalJournal,AriQuality,AriSearch,AriEmergency,AriVault,AriPalette}.java "$test_dir"/{LocalJournalTest,AriToolsTest}.java
java -cp "$output" org.telegram.ui.AriToolsTest
java -cp "$output" org.telegram.ui.LocalJournalTest
