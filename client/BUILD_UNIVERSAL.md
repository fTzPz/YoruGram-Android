# AriVPN Orbit: local universal Android build

Use an authorized Linux x64 machine or WSL2 with a Linux Android SDK. JDK 21, git, Python 3, curl, OpenSSL and Android SDK Platform 36 and Build Tools 35.0.0 and 36.0.0 are required. Initial downloads need network access. No Telegram API credentials, Firebase or paid GitHub-hosted runner are needed.

Check out the commit recorded in the candidate manifest. From its root, set ANDROID_HOME to the actual SDK path and run:

```bash
bash client/build-universal.sh
```

The script pins the ordinary debug build, verifies the downloaded libXray archive and AAR, runs Java and actual loopback TLS regression tests, then verifies package name, version, signing certificate, four ABI directories, native binaries and 16 KiB alignment. It publishes only after all checks pass. Find the APK and SHA256SUMS in artifacts/arivpn-android-<version>-<commit>/. Preserve client/.deps/debug.keystore privately to update previous debug installs; if signing certificates differ, Android refuses an update. Do not remove existing app data without a backup. This is a debug candidate, not a production release.

The manual arivpn-candidate.yml workflow selects the standard ubuntu-24.04 host and checks for a public repository owned by g01638742-hash. A separate manually dispatched self-hosted workflow is provided. It requires a dedicated trusted Linux x64 runner labeled arivpn-build, dependencies installed, and workflow registration on the repository default branch. The candidate branch alone does not register a new workflow. Do not enable paid hosted jobs or expose secrets to untrusted code. No runner registration, workflow dispatch or live device test has been performed by this commit.

On Realme Neo 8 install the resulting single APK, grant VPN permission, import your authorized HTTPS list and confirm the source. Only supported VLESS REALITY Vision profiles are accepted. Third-party subscriptions are one-time imports and are not our own nodes. Do not share links or tokens in logs or Git. Test connection and disconnect, mobile/Wi-Fi, DNS and HTTPS. Always-on stays disabled in this normal candidate.
