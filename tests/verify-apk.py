#!/usr/bin/env python3
"""Verify a full AriGram APK and print a manifest without build secrets."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
import zipfile


def output(*command):
    result = subprocess.run(command, capture_output=True, text=True, timeout=120)
    if result.returncode:
        detail = result.stderr.strip() or result.stdout.strip()
        raise ValueError(f"{Path(command[0]).name} failed: {detail}")
    return result.stdout


def apk_info(aapt, apk, variant):
    badging = output(aapt, "dump", "badging", apk)
    package_info = re.search(
        r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",
        badging, re.MULTILINE,
    )
    min_sdk = re.search(r"^minSdkVersion:'(\d+)'$", badging, re.MULTILINE)
    target_sdk = re.search(r"^targetSdkVersion:'(\d+)'$", badging, re.MULTILINE)
    if not package_info or not min_sdk or not target_sdk:
        raise ValueError("Missing Android package, version, or SDK metadata")
    package, version_code, version_name = package_info.groups()
    expected_package = "app.arigram.messenger.web"
    if variant == "pilot":
        expected_package += ".pilot"
    if package != expected_package:
        raise ValueError(f"Expected package {expected_package}; got {package}")
    debuggable = "application-debuggable" in badging.splitlines()
    if debuggable != (variant != "standalone"):
        raise ValueError(f"Debuggable flag does not match the {variant} variant")
    manifest = output(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", apk)
    test_only = re.search(r"/apk/res/android:testOnly\(0x[0-9a-f]+\)=(.*)$", manifest, re.MULTILINE)
    if test_only and test_only.group(1).strip() != "false":
        raise ValueError("An installable candidate cannot declare android:testOnly")
    return {
        "package": package,
        "version_name": version_name,
        "version_code": int(version_code),
        "min_sdk": int(min_sdk.group(1)),
        "target_sdk": int(target_sdk.group(1)),
        "debuggable": debuggable,
        "test_only": False,
    }


def verify_elf_load_segments(library, size, elf_class, name):
    """Reject truncated program tables and LOAD segments incompatible with the ABI page size."""
    header_size, ph_size = (64, 56) if elf_class == 2 else (52, 32)
    minimum = 16384 if elf_class == 2 else 4096
    library.seek(0)
    header = library.read(header_size)
    if len(header) != header_size:
        raise ValueError(f"Truncated ELF header for {name}")
    if elf_class == 2:
        phoff = struct.unpack_from("<Q", header, 32)[0]
        ehsize, phentsize, phnum = struct.unpack_from("<HHH", header, 52)
    else:
        phoff = struct.unpack_from("<I", header, 28)[0]
        ehsize, phentsize, phnum = struct.unpack_from("<HHH", header, 40)
    if (ehsize != header_size or phentsize != ph_size or not 1 <= phnum <= 1024
            or phoff < header_size or phoff + phnum * ph_size > size):
        raise ValueError(f"Invalid ELF program table for {name}")
    library.seek(phoff)
    loaded = 0
    for _ in range(phnum):
        raw = library.read(ph_size)
        if len(raw) != ph_size:
            raise ValueError(f"Truncated ELF program table for {name}")
        if elf_class == 2:
            kind, _, offset, vaddr, _, filesz, memsz, align = struct.unpack("<IIQQQQQQ", raw)
        else:
            kind, offset, vaddr, _, filesz, memsz, _, align = struct.unpack("<IIIIIIII", raw)
        if kind != 1:  # PT_LOAD
            continue
        loaded += 1
        if (align < minimum or align & (align - 1) or offset % align != vaddr % align
                or filesz > memsz or offset > size or filesz > size - offset):
            raise ValueError(f"Invalid ELF LOAD segment alignment or bounds for {name}; need {minimum} bytes")
    if not loaded:
        raise ValueError(f"Missing ELF LOAD segment for {name}")


def verify_native_libraries(apk, variant, target=None):
    native_abis = {
        "arm64-v8a": (2, 183),
        "armeabi-v7a": (1, 40),
        "x86": (1, 3),
        "x86_64": (2, 62),
    }
    if target is None:
        target = "arm64-v8a" if variant == "pilot" else "universal"
    if target not in {*native_abis, "universal"} or (variant == "pilot" and target != "arm64-v8a"):
        raise ValueError("Invalid target for this build variant")
    required_abis = set(native_abis) if target == "universal" else {target}
    required_libraries = {"libtmessages.49.so", "libtwidget.so", "libwg-go.so"}
    libraries = {}
    with zipfile.ZipFile(apk) as archive:
        for entry in archive.infolist():
            match = re.fullmatch(r"lib/([^/]+)/([^/]+\.so)", entry.filename)
            if match:
                abi, library = match.groups()
                if library in libraries.setdefault(abi, {}):
                    raise ValueError(f"Duplicate native library: {entry.filename}")
                libraries[abi][library] = entry
        if libraries.keys() != required_abis:
            raise ValueError(f"{variant} requires exactly {sorted(required_abis)}; got {sorted(libraries)}")
        for abi, entries in sorted(libraries.items()):
            missing = required_libraries - entries.keys()
            if missing:
                raise ValueError(f"Missing native libraries for {abi}: {', '.join(sorted(missing))}")
            expected_class, expected_machine = native_abis[abi]
            for entry in entries.values():
                with archive.open(entry) as library:
                    header = library.read(20)
                    if (len(header) < 20 or header[:4] != b"\x7fELF"
                            or header[4] != expected_class or header[5] != 1
                            or struct.unpack_from("<HH", header, 16) != (3, expected_machine)):
                        raise ValueError(f"Invalid ELF architecture or type for {entry.filename}")
                    verify_elf_load_segments(library, entry.file_size, expected_class, entry.filename)
    return sorted(libraries)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("upstream", type=Path)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--variant", choices=("debug", "pilot", "standalone"), required=True)
    parser.add_argument("--project-commit", required=True)
    parser.add_argument("--api-parameters", choices=("workflow-configured", "upstream-sample"), required=True)
    parser.add_argument("--fcm", choices=("true", "false"), required=True)
    parser.add_argument("--service-origin", choices=("true", "false"), required=True)
    parser.add_argument("--abi", choices=("arm64-v8a","armeabi-v7a","x86","x86_64","universal"))
    parser.add_argument("--baseline-dir", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"[a-f0-9]{40}", args.project_commit):
        parser.error("--project-commit must be the full source commit SHA")

    try:
        upstream_commit = output("git", "-C", args.upstream, "rev-parse", "HEAD").strip()
        lock = Path(__file__).resolve().parents[1] / "upstream.lock"
        if upstream_commit != lock.read_text().splitlines()[1].strip():
            raise ValueError("Upstream checkout does not match upstream.lock")
        apk = args.apk
        build_tools = args.build_tools
        info = apk_info(build_tools / "aapt2", apk, args.variant)
        signatures = output(build_tools / "apksigner", "verify", "--print-certs", apk)
        certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$",
                                  signatures, re.MULTILINE)
        if not certificates:
            raise ValueError("No signing certificate SHA-256 reported by apksigner")
        abis = verify_native_libraries(apk, args.variant, args.abi)
        with zipfile.ZipFile(apk) as archive:
            if archive.testzip() is not None:
                raise ValueError("APK CRC failure")
            if len(set(archive.namelist())) != len(archive.namelist()):
                raise ValueError("Duplicate APK paths")
            with archive.open("classes.dex") as dex:
                if dex.read(4) != b"dex\n":
                    raise ValueError("Invalid primary DEX")
        if args.variant == "standalone" and len(abis) == 4 and not 250_000_000 <= apk.stat().st_size <= 370_000_000:
            raise ValueError(f"Universal release size {apk.stat().st_size} bytes is outside 250–370 MB; review real contents, never pad the file")
        output(build_tools / "zipalign", "-c", "-P", "16", "4", apk)
        localization_command = [
            sys.executable, Path(__file__).with_name("verify-apk-localizations.py"),
            args.upstream, apk, "--aapt2", build_tools / "aapt2",
        ]
        if args.baseline_dir:
            localization_command.extend(["--baseline-dir", args.baseline_dir])
        localizations = json.loads(output(*localization_command))
        digest = hashlib.sha256()
        with apk.open("rb") as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(block)
    except (OSError, ValueError, KeyError, subprocess.TimeoutExpired, zipfile.BadZipFile) as error:
        sys.exit(f"AriGram APK verification failed: {error}")

    print(json.dumps({
        "product": "AriGram",
        "artifact_type": "full-telegram-client",
        "platform": "android",
        "variant": args.variant,
        "file": apk.name,
        "bytes": apk.stat().st_size,
        "sha256": digest.hexdigest(),
        "project_commit": args.project_commit,
        "upstream_commit": upstream_commit,
        **info,
        "abis": abis,
        "certificate_sha256": [certificate.lower() for certificate in certificates],
        "build_parameters": {
            "telegram_api_parameters": args.api_parameters,
            "fcm_configured": args.fcm == "true",
            "service_origin_configured": args.service_origin == "true",
        },
        "checks": {
            "signature_verified": True,
            "zip_alignment_16k": True,
            "elf_load_alignment": {"64_bit": 16384, "32_bit": 4096},
            "localizations": localizations,
            "device_runtime_tested": False,
        },
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
