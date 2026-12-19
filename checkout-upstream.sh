#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
destination=${1:-"$root/upstream"}
readarray -t upstream < "$root/upstream.lock"
if [[ -e "$destination" ]]; then
    printf 'Choose an empty destination path: %s\n' "$destination" >&2
    exit 1
fi

git init --quiet "$destination"
git -C "$destination" remote add origin "${upstream[0]}"
git -C "$destination" fetch --no-tags --depth=1 origin "${upstream[1]}"
git -C "$destination" -c core.autocrlf=false checkout --quiet --detach FETCH_HEAD
test "$(git -C "$destination" rev-parse HEAD)" = "${upstream[1]}"
git -C "$destination" apply --check "$root/patches/arigram.patch"
git -C "$destination" apply "$root/patches/arigram.patch"
# Replace the pinned upstream credentials file without embedding its old constants in a patch.
cp "$root/patches/BuildVars.java.in" "$destination/TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java"
git -C "$destination" apply --check "$root/patches/account-tools.patch"
git -C "$destination" apply "$root/patches/account-tools.patch"
git -C "$destination" apply --check "$root/patches/pilot.patch"
git -C "$destination" apply "$root/patches/pilot.patch"
git -C "$destination" apply --check "$root/patches/chat-guard.patch"
git -C "$destination" apply "$root/patches/chat-guard.patch"
git -C "$destination" apply --check "$root/patches/arimoderation.patch"
git -C "$destination" apply "$root/patches/arimoderation.patch"
git -C "$destination" apply --check "$root/patches/arivpn-handshake.patch"
git -C "$destination" apply "$root/patches/arivpn-handshake.patch"
git -C "$destination" apply --check "$root/patches/arivpn-client.patch"
git -C "$destination" apply "$root/patches/arivpn-client.patch"
git -C "$destination" apply --check "$root/patches/localization-assets.patch"
git -C "$destination" apply "$root/patches/localization-assets.patch"
git -C "$destination" apply --check "$root/patches/local-safety.patch"
git -C "$destination" apply "$root/patches/local-safety.patch"
git -C "$destination" apply --check "$root/patches/arishield-dashboard.patch"
git -C "$destination" apply "$root/patches/arishield-dashboard.patch"
git -C "$destination" apply --check "$root/patches/arishield-qr.patch"
git -C "$destination" apply "$root/patches/arishield-qr.patch"
git -C "$destination" apply --check "$root/patches/native-debug-symbols.patch"
git -C "$destination" apply "$root/patches/native-debug-symbols.patch"
git -C "$destination" apply --check "$root/patches/abi-selection.patch"
git -C "$destination" apply "$root/patches/abi-selection.patch"
git -C "$destination" apply --check "$root/patches/ari-inspection.patch"
git -C "$destination" apply "$root/patches/ari-inspection.patch"
git -C "$destination" apply --check "$root/patches/local-journal.patch"
git -C "$destination" apply "$root/patches/local-journal.patch"
git -C "$destination" apply --check "$root/patches/amoled.patch"
git -C "$destination" apply "$root/patches/amoled.patch"
git -C "$destination" apply --check "$root/patches/journal-search.patch"
git -C "$destination" apply "$root/patches/journal-search.patch"
git -C "$destination" apply --check "$root/patches/ari-tools.patch"
git -C "$destination" apply "$root/patches/ari-tools.patch"
git -C "$destination" diff --check
if [[ "${2:-}" == "--submodules" ]]; then
    git -C "$destination" submodule update --init --recursive --depth=1
    widget="$destination/TMessagesProj/jni/twidget/twidget"
    git -C "$widget" apply --check "$root/patches/twidget-touch.patch"
    git -C "$widget" apply "$root/patches/twidget-touch.patch"
    git -C "$widget" diff --check
fi
