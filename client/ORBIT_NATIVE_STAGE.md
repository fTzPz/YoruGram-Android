# AriVPN Orbit: first native screen restructuring

This source-only stage changes the standalone Android app's MainActivity, not the AriGram messenger or the VPN engines.

- A VPN home page, subscriptions and servers page, and profile/settings page. Page selection survives Activity recreation. A connected VPN can still be stopped from all three pages.
- A visible add/replace subscription action on the home page. Explicit foreground clipboard import of one plain-text item, manual entry and existing file import. No background clipboard reading, no URI resolution, and no automatic start. The existing strict HTTPS origin confirmation and encrypted storage path remain authoritative.
- Profile and settings retain account pairing, Cloud, routing, experimental auto and Smart Connect, WireGuard, diagnostics and licenses.
- Refined dark palette and high-contrast gradient hero. This is the first native Orbit increment, not a pixel-complete implementation of the design reference.
- Only a single saved imported subscription is supported by existing runtime. Generic subscription formats, multi-subscription storage, QR scanning, full Orbit components, protocol expansion and Windows parity remain pending. No fake node/speed labels.

Review checklist: on Android 7+, test all pages and rotation, imported/expired/failed subscription and replacement, valid/empty/non-text/oversized clipboard, cancellation, HTTPS confirmation, file chooser, storage failure, account pairing and logout, WireGuard mode, routing error, permission deny/allow, disconnect from every page, theme and screen reader. Test account and imported VPN independently. No Android SDK/device build was run for this source-only stage. Do not publish a release or claim live tunnel validation from this change.
