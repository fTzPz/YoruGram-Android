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


ARCH = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}


def verify_elf(name, data):
    abi = name.split("/")[1]
    elf_class, machine = ARCH[abi]
    if (len(data) < 64 or data[:4] != b"\x7fELF" or data[4:7] != bytes([elf_class, 1, 1])
            or struct.unpack_from("<HH", data, 16) != (3, machine)):
        raise ValueError(f"ELF header or ABI mismatch: {name}")
    wide = elf_class == 2
    table = struct.unpack_from("<Q" if wide else "<I", data, 32 if wide else 28)[0]
    size, count = struct.unpack_from("<HH", data, 54 if wide else 42)
    if size != (56 if wide else 32) or not count or table + count * size > len(data):
        raise ValueError(f"Invalid ELF program header table: {name}")
    alignments = []
    for index in range(count):
        fields = struct.unpack_from("<IIQQQQQQ" if wide else "<8I", data, table + index * size)
        if fields[0] != 1:
            continue
        if wide:
            _, _, start, address, _, filesz, memsz, alignment = fields
        else:
            _, start, address, _, filesz, memsz, _, alignment = fields
        if (filesz > memsz or start + filesz > len(data) or alignment < (16384 if wide else 4096)
                or alignment & (alignment - 1) or (address - start) % alignment):
            raise ValueError(f"Incompatible ELF PT_LOAD: {name}")
        alignments.append(alignment)
    if not alignments:
        raise ValueError(f"ELF without loadable segments: {name}")
    return {"path": name, "machine": machine, "bits": 64 if wide else 32,
            "load_alignments": alignments, "sha256": hashlib.sha256(data).hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--project-commit")
    parser.add_argument("--source-sha256")
    parser.add_argument("--abi", choices=["universal", *ARCH], default="universal")
    parser.add_argument("--package")
    parser.add_argument("--version-code", type=int)
    parser.add_argument("--expected-certificate", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--experimental-always-on", action="store_true")
    args = parser.parse_args()
    if not (args.project_commit or args.source_sha256):
        parser.error("Provide --project-commit or --source-sha256")
    if args.source_sha256 and not re.fullmatch(r"[a-f0-9]{64}", args.source_sha256):
        parser.error("--source-sha256 must name the SHA-256 of the source input manifest")
    if args.project_commit and not re.fullmatch(r"[a-f0-9]{40}", args.project_commit):
        parser.error("--project-commit must be a complete source commit SHA")
    if not re.fullmatch(r"[a-f0-9]{64}", args.expected_certificate):
        parser.error("--expected-certificate must be a SHA-256 fingerprint")
    aapt = args.build_tools / "aapt2"
    badging = output(aapt, "dump", "badging", args.apk)
    package_info = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    allowed_packages = {"app.arigram.vpn.debug.alwayson"} if args.experimental_always_on else {"app.arigram.vpn", "app.arigram.vpn.debug", "app.arigram.vpn.lab", "app.arigram.vpn.lab023", "app.arigram.vpn.lab024"}
    if not package_info or package_info[1] not in allowed_packages:
        raise ValueError("Not a standalone AriVPN APK")
    if args.package and package_info[1] != args.package:
        raise ValueError("Unexpected application ID")
    if args.version_code and int(package_info[2]) != args.version_code:
        raise ValueError("Unexpected version code")
    if package_info[3] != args.version:
        raise ValueError("Unexpected artifact version")
    manifest = output(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", args.apk)
    if package_info[1] in {"app.arigram.vpn.lab", "app.arigram.vpn.lab023", "app.arigram.vpn.lab024"} and not re.search(r':debuggable\([^)]*\)=true', manifest):
        raise ValueError("Lab build must be marked debuggable")
    expected = "true" if args.experimental_always_on else "false"
    service_opt_ins = re.findall(r'="android\.net\.VpnService\.SUPPORTS_ALWAYS_ON"[^\n]*\n[^\n]*:value\([^)]*\)=(true|false)', manifest)
    coordinator = re.search(r'="app\.arigram\.vpn\.AutoConnectService"[^\n]*\n[^\n]*:enabled\([^)]*\)=(true|false)', manifest)
    if service_opt_ins != [expected, expected] or not coordinator or coordinator[1] != expected:
        raise ValueError("Always-on manifest gating differs from the intended build mode")
    if not re.search(r':allowBackup\([^)]*\)=false', manifest) or not re.search(r':usesCleartextTraffic\([^)]*\)=false', manifest):
        raise ValueError("Protected-storage or HTTPS manifest defaults changed")
    signatures = output(args.build_tools / "apksigner", "verify", "--verbose", "--print-certs", args.apk)
    if "Verified using v2 scheme (APK Signature Scheme v2): true" not in signatures:
        raise ValueError("Missing or invalid APK v2 signature")
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$", signatures, re.M)
    if [item.lower() for item in certificates] != [args.expected_certificate]:
        raise ValueError("The APK does not have the expected update signing certificate")
    output(args.build_tools / "zipalign", "-c", "-P", "16", "4", args.apk)
    required = set(ARCH) if args.abi == "universal" else {args.abi}
    native = []
    with zipfile.ZipFile(args.apk) as archive:
        if len(set(archive.namelist())) != len(archive.namelist()):
            raise ValueError("Duplicate APK entries")
        corrupt = archive.testzip()
        if corrupt:
            raise ValueError("APK CRC check failed")
        libs = [item for item in archive.namelist() if re.fullmatch(r"lib/[^/]+/[^/]+\.so", item)]
        if {item.split("/")[1] for item in libs} != required:
            raise ValueError("Packaged ABI set differs from requested ABI")
        for abi in required:
            for name in ("libgojni.so", "libwg-go.so", "libwg.so", "libwg-quick.so"):
                if f"lib/{abi}/{name}" not in libs:
                    raise ValueError(f"Missing {name} for {abi}")
        for name in libs:
            native.append(verify_elf(name, archive.read(name)))
        dex = b"".join(archive.read(name) for name in archive.namelist() if re.fullmatch(r"classes\d*\.dex", name))
        classes = ["NativeVpnAccount", "VpnPairingClient$Recovery", "VpnSubscriptionStore", "RealityVpnService"]
        classes.extend(["VpnRoutingPolicy", "ShieldDiagnostics", "VpnIntegrity"])
        classes.extend(["VpnAutoConnect", "VpnAutoConnectPlan", "AutoConnectService"])
        for name in classes:
            if ("Lapp/arigram/vpn/" + name + ";").encode() not in dex:
                raise ValueError("Required application class absent from DEX")
        if package_info[1] in {"app.arigram.vpn.lab", "app.arigram.vpn.lab023", "app.arigram.vpn.lab024"}:
            for marker in (b"streaming", b"application/vnd.arivpn.orbit.streaming+json", b"minecraft", b"microsoft", b"application/vnd.arivpn.orbit.games+json",
                           args.expected_certificate.encode()):
                if marker not in dex:
                    raise ValueError("Orbit v5 or signer metadata missing in DEX")
        if b"Lapp/arigram/vpn/NativeVpnAccountTest;" in dex:
            raise ValueError("JVM fixture packaged into APK")
    report = {
        "product": "AriVPN", "artifact_type": "standalone-vpn-client", "platform": "android",
        "project_commit": args.project_commit, "source_sha256": args.source_sha256, "filename": args.apk.name,
        "bytes": args.apk.stat().st_size, "sha256": hashlib.sha256(args.apk.read_bytes()).hexdigest(),
        "package": package_info[1], "version_code": int(package_info[2]), "version_name": package_info[3],
        "certificate_sha256": args.expected_certificate, "abis": sorted(required),
        "experimental_always_on": args.experimental_always_on,
        "checks": {"signature_and_update_certificate": True, "zip_alignment_16k": True,
                   "always_on_manifest_gate": True, "backup_and_cleartext_disabled": True,
                   "crc": True, "required_dex_classes": classes, "signature_v2": True, "elf_libraries": native,
                   "android_runtime_tested": False, "keystore_runtime_tested": False,
                   "external_vpn_datapath_tested": False},
    }
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
