#!/usr/bin/env python3
"""Verify a standalone AriVPN APK; this does not assert Android runtime acceptance."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import zipfile


def output(*command):
    result = subprocess.run(command, capture_output=True, text=True, timeout=120)
    if result.returncode:
        raise ValueError(f"{Path(command[0]).name} failed: {result.stderr.strip()}")
    return result.stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--project-commit", required=True)
    parser.add_argument("--expected-certificate", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--experimental-always-on", action="store_true")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-f0-9]{40}", args.project_commit):
        parser.error("--project-commit must be a complete source commit SHA")
    if not re.fullmatch(r"[a-f0-9]{64}", args.expected_certificate):
        parser.error("--expected-certificate must be a SHA-256 fingerprint")
    aapt = args.build_tools / "aapt2"
    badging = output(aapt, "dump", "badging", args.apk)
    package_info = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    allowed_packages = {"app.arigram.vpn.debug.alwayson"} if args.experimental_always_on else {"app.arigram.vpn", "app.arigram.vpn.debug"}
    if not package_info or package_info[1] not in allowed_packages:
        raise ValueError("Not a standalone AriVPN APK")
    if package_info[3] != args.version:
        raise ValueError("Unexpected artifact version")
    manifest = output(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", args.apk)
    expected = "true" if args.experimental_always_on else "false"
    service_opt_ins = re.findall(r'="android\.net\.VpnService\.SUPPORTS_ALWAYS_ON"[^\n]*\n[^\n]*:value\([^)]*\)=(true|false)', manifest)
    coordinator = re.search(r'="app\.arigram\.vpn\.AutoConnectService"[^\n]*\n[^\n]*:enabled\([^)]*\)=(true|false)', manifest)
    if service_opt_ins != [expected, expected] or not coordinator or coordinator[1] != expected:
        raise ValueError("Always-on manifest gating differs from the intended build mode")
    if not re.search(r':allowBackup\([^)]*\)=false', manifest) or not re.search(r':usesCleartextTraffic\([^)]*\)=false', manifest):
        raise ValueError("Protected-storage or HTTPS manifest defaults changed")
    signatures = output(args.build_tools / "apksigner", "verify", "--print-certs", args.apk)
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$", signatures, re.M)
    if [item.lower() for item in certificates] != [args.expected_certificate]:
        raise ValueError("The APK does not have the expected update signing certificate")
    output(args.build_tools / "zipalign", "-c", "-P", "16", "4", args.apk)
    required = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
    native = []
    with zipfile.ZipFile(args.apk) as archive:
        corrupt = archive.testzip()
        if corrupt:
            raise ValueError("APK CRC check failed")
        libs = [item for item in archive.namelist() if re.fullmatch(r"lib/[^/]+/[^/]+\.so", item)]
        if {item.split("/")[1] for item in libs} != required:
            raise ValueError("The universal APK does not have all four ABI directories")
        for abi in required:
            for name in ("libgojni.so", "libwg-go.so"):
                if f"lib/{abi}/{name}" not in libs:
                    raise ValueError(f"Missing {name} for {abi}")
        for name in libs:
            data = archive.read(name)
            if data[:4] != b"\x7fELF" or data[5] != 1:
                raise ValueError("Unexpected native binary format")
            if data[4] != 2:
                continue
            offset = struct.unpack_from("<Q", data, 32)[0]
            size, count = struct.unpack_from("<HH", data, 54)
            alignments = [struct.unpack_from("<Q", data, offset + index * size + 48)[0]
                          for index in range(count) if struct.unpack_from("<I", data, offset + index * size)[0] == 1]
            if not alignments or min(alignments) < 16384:
                raise ValueError("ELF64 PT_LOAD segment is not compatible with 16 KiB pages")
            native.append({"path": name, "load_alignments": alignments})
        dex = b"".join(archive.read(name) for name in archive.namelist() if re.fullmatch(r"classes\d*\.dex", name))
        classes = ["NativeVpnAccount", "VpnPairingClient$Recovery", "VpnSubscriptionStore", "RealityVpnService"]
        classes.extend(["VpnRoutingPolicy", "ShieldDiagnostics", "VpnIntegrity"])
        classes.extend(["VpnAutoConnect", "VpnAutoConnectPlan", "AutoConnectService"])
        for name in classes:
            if ("Lapp/arigram/vpn/" + name + ";").encode() not in dex:
                raise ValueError("Required application class absent from DEX")
        if b"Lapp/arigram/vpn/NativeVpnAccountTest;" in dex:
            raise ValueError("JVM fixture packaged into APK")
    report = {
        "product": "AriVPN", "artifact_type": "standalone-vpn-client", "platform": "android",
        "project_commit": args.project_commit, "filename": args.apk.name,
        "bytes": args.apk.stat().st_size, "sha256": hashlib.sha256(args.apk.read_bytes()).hexdigest(),
        "package": package_info[1], "version_code": int(package_info[2]), "version_name": package_info[3],
        "certificate_sha256": args.expected_certificate, "abis": sorted(required),
        "experimental_always_on": args.experimental_always_on,
        "checks": {"signature_and_update_certificate": True, "zip_alignment_16k": True,
                   "always_on_manifest_gate": True, "backup_and_cleartext_disabled": True,
                   "crc": True, "required_dex_classes": classes, "elf64_libraries": native,
                   "android_runtime_tested": False, "keystore_runtime_tested": False,
                   "external_vpn_datapath_tested": False},
    }
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
