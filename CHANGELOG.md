# Changelog

All notable changes to X Omnicron are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/). Each release on the
[Releases page](https://github.com/dev-shinigami-2026/X-Omnicron/releases) has the full notes,
the downloads and their checksums.

## [Unreleased]

## [0.2.0] - 2026-12-14

First public release. Full notes:
[RELEASE-NOTES.md](X-Omnicron-Distribution/Documentation/RELEASE-NOTES.md).

### Added

- Packages for Windows (x64, ARM64), macOS (Apple silicon, Intel), Linux (`.deb`, `.rpm`,
  `.AppImage` on x64 and ARM64) and Android, each built, installed and started by GitHub Actions
  before it is published, scanned for malware, with checksums and build provenance attestations.
- Automatic discovery on the local network, and a USB cable link through adb.
- Optional connection password for pairing new devices.
- Messages between devices, sharing from any Android app, and phone notifications on the computer
  (opt-in).
- System tray mode and start at sign-in (Windows).
- Web viewer (preview): an iPad or another browser can show and control the computer's screen.
- Wireless and USB screen streaming profiles, with measured statistics.
- New design with dark and light themes and four accent colours.

### Security

- Everything stored on a device is encrypted with AES-256-GCM, its key sealed by Windows DPAPI or
  the Android Keystore (an owner-only file on macOS and Linux).
- Per-device permissions (Allowed, Ask every time, Blocked) for every feature.
- Security Center with active sessions and alerts; tamper-evident connection history.

[Unreleased]: https://github.com/dev-shinigami-2026/X-Omnicron/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/dev-shinigami-2026/X-Omnicron/releases/tag/v0.2.0
