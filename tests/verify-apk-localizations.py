#!/usr/bin/env python3
"""Check AriGram translations in an actual, fully assembled Android APK.

Usage: python3 tests/verify-apk-localizations.py CLIENT_TREE APK --aapt2 AAPT2
The optional baseline directory contains the previous APK's localization_*.bin
assets and verifies that the additional AriGram keys preserve upstream entries.
"""

import argparse
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
from xml.etree import ElementTree
import zipfile


def name_hash(name):
    result = 0
    encoded = name.encode("utf-16-be")
    for offset in range(0, len(encoded), 2):
        result = (31 * result + int.from_bytes(encoded[offset:offset + 2], "big")) & 0xFFFFFFFF
    return result


def read_localization(data):
    """Read the pinned Telegram SerializedData count/hash/TL-string format."""
    offset = 0

    def take(length):
        nonlocal offset
        if length < 0 or offset + length > len(data):
            raise ValueError("truncated_localization_asset")
        result = data[offset:offset + length]
        offset += length
        return result

    count = struct.unpack("<I", take(4))[0]
    if count > 100_000:
        raise ValueError("invalid_localization_count")
    entries = {}
    for _ in range(count):
        key = struct.unpack("<I", take(4))[0]
        first = take(1)[0]
        prefix = 1
        if first == 254:
            length = int.from_bytes(take(3), "little")
            prefix = 4
        elif first < 254:
            length = first
        else:
            raise ValueError("invalid_localization_string_length")
        value = take(length).decode("utf-8")
        padding = take(-(length + prefix) % 4)
        if any(padding) or key in entries:
            raise ValueError("invalid_localization_padding_or_duplicate_hash")
        entries[key] = value
    if offset != len(data):
        raise ValueError("trailing_localization_bytes")
    return entries


def expected_strings(path):
    result = {}
    for string in ElementTree.parse(path).getroot().findall("string"):
        name = string.attrib["name"]
        if name in result:
            raise ValueError("duplicate_source_string")
        # Source XML uses Android's string escapes; these are normalized by
        # the pinned Telegram generator before writing its UTF-8 assets.
        result[name] = "".join(string.itertext()).replace("\\n", "\n").replace("\\", "").replace("&lt;", "<")
    return result


def android_resource_values(aapt2, apk, names):
    result = subprocess.run([str(aapt2), "dump", "resources", str(apk)],
                            capture_output=True, text=True, check=True, timeout=60)
    current = None
    values = {}
    for line in result.stdout.splitlines():
        match = re.match(r"^\s*resource \S+ string/(\S+)", line)
        if match:
            current = match.group(1) if match.group(1) in names else None
            continue
        if line.lstrip().startswith("resource "):
            current = None
        if current:
            match = re.match(r"^\s+\(([^)]*)\) (\".*\")$", line)
            if match:
                values.setdefault(current, {})[match.group(1)] = json.loads(match.group(2))
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("client_tree", type=Path)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt2", type=Path, required=True)
    parser.add_argument("--baseline-dir", type=Path)
    args = parser.parse_args()
    resources = args.client_tree / "TMessagesProj/src/main/res"
    source = {
        "en": expected_strings(resources / "values/arigram.xml"),
        "ru": expected_strings(resources / "values-ru/arigram.xml"),
    }
    if set(source["en"]) != set(source["ru"]):
        raise ValueError("source_translation_keys_differ")
    hashes = [name_hash(name) for name in source["en"]]
    if len(hashes) != len(set(hashes)):
        raise ValueError("source_translation_hash_collision")
    report = {"ok": True, "own_keys_per_language": len(hashes), "binary_maps": {},
              "direct_android_resources": {}, "upstream_entries_preserved": None}
    with zipfile.ZipFile(args.apk) as archive:
        for language, expected in source.items():
            entries = read_localization(archive.read(f"assets/localization_{language}.bin"))
            missing = [name for name in expected if name_hash(name) not in entries]
            changed = [name for name, value in expected.items()
                       if name_hash(name) in entries and entries[name_hash(name)] != value]
            report["binary_maps"][language] = {
                "entries": len(entries), "verified_own_keys": len(expected) - len(missing) - len(changed),
                "missing_keys": missing, "incorrect_values": changed,
            }
            report["ok"] &= not missing and not changed
        if args.baseline_dir:
            preserved = 0
            baseline_files = sorted(args.baseline_dir.glob("localization_*.bin"))
            if not baseline_files:
                raise ValueError("empty_baseline_directory")
            for path in baseline_files:
                previous = read_localization(path.read_bytes())
                current = read_localization(archive.read("assets/" + path.name))
                if any(current.get(key) != value for key, value in previous.items()):
                    raise ValueError("upstream_localization_entry_changed")
                preserved += len(previous)
            report["upstream_entries_preserved"] = preserved
            report["upstream_language_files_verified"] = len(baseline_files)
    actual = android_resource_values(args.aapt2, args.apk, set(source["en"]))
    for language, qualifier in (("en", ""), ("ru", "ru")):
        missing = [name for name in source[language] if qualifier not in actual.get(name, {})]
        changed = [name for name, value in source[language].items()
                   if qualifier in actual.get(name, {}) and actual[name][qualifier] != value]
        report["direct_android_resources"][language] = {
            "verified_own_keys": len(source[language]) - len(missing) - len(changed),
            "missing_keys": missing, "incorrect_values": changed,
        }
        report["ok"] &= not missing and not changed
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
