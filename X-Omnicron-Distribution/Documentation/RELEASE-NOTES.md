# X Omnicron 0.2.0 — Release notes

Works fully offline between your own devices: local Wi-Fi, a hotspot or a USB cable. No account, no cloud. See INSTALLATION.md to pick and install the right file, and SUPPORTED-PLATFORMS.md for what each system can do and how it was tested.

## New platforms

- Packages for Windows ARM64, Ubuntu/Debian (`.deb`), Fedora (`.rpm`), any Linux (`.AppImage`) on x64 and ARM64, and macOS (`.dmg`) for Apple silicon and Intel, built and install-tested by GitHub Actions. These are **previews**: they install and start on those systems, but haven't yet been tested with other devices on real hardware.
- The installed app is named "X Omnicron" with its own icon on every system.
- iOS and iPadOS: not available (no iOS app exists yet).

## Security information

- Release packages carry SHA-256 checksums (`CHECKSUMS.txt`). Signing: the Android APK is signed with the project's release key; Windows and macOS packages are code-signed and notarised only when the project's certificates are configured, otherwise the release text says they are unsigned.
- No signing keys, passwords or certificates are stored in this repository.
## New in 0.2.0

**Connecting**
- Devices find each other by themselves on the same network. Typing an IP address is no longer needed or offered.
- USB cable: when the computer has Android platform tools (adb) and the phone has USB debugging on, X Omnicron sets up the cable link itself and prefers it over Wi-Fi. An existing Wi-Fi session moves to the cable when it's plugged in.
- Optional connection password for pairing new devices. Stored only as a salted PBKDF2 hash (600,000 rounds), sealed with Windows DPAPI or the Android Keystore, and checked with a challenge bound to the encrypted connection, so it is never sent. Five wrong tries lock pairing for 30 seconds, doubling up to 15 minutes. Trusted devices reconnect without it.

**Security**
- Per-device permissions, each independent: Allowed, Ask every time, or Blocked (files, clipboard, screen, mouse, keyboard).
- Security Center: active sessions with pause and disconnect, "Disconnect all" (with confirmation), alerts, and the protections actually in use.
- Connection history: one record per session (device, method, start, end, duration, features used), with search, filters, a timeline and a calendar, and CSV/PDF export on the computer.
- Local records are tamper-evident: each carries the hash of the one before it, and "Check integrity" finds edits. They are not tamper-proof: someone with full access to the device could rewrite them all. Retention: 30, 90 or 365 days, or forever.
- Device details (model, OS version, memory, screen) are shared only with trusted devices, and only if that device's user allows it.

**Screen streaming**
- Wireless and USB profiles, chosen automatically from the connection. The USB profile starts at the highest quality of the chosen mode instead of working up to it; both lower quality, then resolution, then frame rate as soon as frames queue.
- The phone's statistics panel and the computer's Settings > Display and performance show the profile in use and measured numbers (frame rate, latency, bitrate, resolution, quality).

**Design**
- New look on both apps: dark and light themes (or follow the system), four accent colours, redesigned buttons, fields and cards, and fewer animations when the system asks for reduced motion.

## Measured, not assumed

USB vs Wi-Fi was measured on a vivo V2312 (Android 15, 60 Hz) streaming a Windows 11 laptop's main display (1920×1200, GPU capture), about a minute each, with whatever was on screen at the time (not a fixed test scene):

| | USB cable (adb tunnel) | Wi-Fi (PC hotspot) |
| --- | --- | --- |
| Base round trip (frame drawn and acknowledged) | 6–21 ms, mostly ~10 ms | 11–21 ms, mostly ~12 ms |
| Peak bitrate seen | ~22 Mb/s | ~12 Mb/s |
| Where the stream settled under motion | 960×600, quality 40 %, ~30 fps | 1440×900 to 1920×1200, quality 55–78 %, up to 60 fps |

The cable gave a slightly lower base latency and carried more data at its peak, but on this phone it did **not** give a better picture: under heavy motion, frames queued and the stream stepped down further than on Wi-Fi. Because the screen content differed between the two runs, this is not a controlled benchmark. No claim is made that USB is faster; use whichever works better for you.

## Known limits

- Linux and macOS: screen sharing uses software capture (up to 30 frames/s); Linux needs an X11 session for screen sharing and remote control; macOS needs Screen Recording and Accessibility permission.

- Bluetooth and Wi-Fi Direct discovery are not implemented.
- USB needs adb on the computer and USB debugging on the phone.
- The connection password protects pairing; a stolen copy of the stored hash could be attacked offline like any password hash, so use a long one. No software can promise to be completely secure.
- Showing a phone's notifications on the computer and browsing a device's files remotely are not available.
