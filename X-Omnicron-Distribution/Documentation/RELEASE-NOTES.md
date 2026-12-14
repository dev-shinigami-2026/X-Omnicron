# X Omnicron 0.2.0 — Release notes

Works fully offline between your own devices: local Wi-Fi, a hotspot or a USB cable. No account, no cloud. See INSTALLATION.md to pick and install the right file, and SUPPORTED-PLATFORMS.md for what each system can do and how it was tested.

## New platforms

- Packages for Windows ARM64, Ubuntu/Debian (`.deb`), Fedora (`.rpm`), any Linux (`.AppImage`) on x64 and ARM64, and macOS (`.dmg`) for Intel Macs, each built and install-tested by GitHub Actions. SUPPORTED-PLATFORMS.md says how far each system has been tested.
- Mac with Apple silicon: no package in this release yet. GitHub had no Apple-silicon build machine free for this project; the package will follow in a later release.
- The installed app is named "X Omnicron" with its own icon on every system.
- iPad and other tablets (**preview**): the computer app can serve a web viewer (Settings > Display > Web viewer, off by default). Safari on an iPad then shows the computer's screen and controls it by touch, after a one-time certificate setup and the same pairing code check as other devices. Not yet tested on a real iPad.
- iOS and iPadOS apps: not available (no iOS app exists yet).

## Security information

- Release packages carry SHA-256 checksums (`CHECKSUMS.txt`). Signing: the Android APK is signed with the project's release key when one is configured; otherwise it is a test APK signed with a temporary key (marked `Android-test`), and a newer test APK needs the old app uninstalled first. Windows and macOS packages are code-signed and notarised only when the project's certificates are configured; otherwise they are unsigned, and the release text says so.
- No signing keys, passwords or certificates are stored in this repository.
## New in 0.2.0

**Connecting**
- Devices find each other by themselves on the same network. Typing an IP address is no longer needed or offered.
- USB cable: when the computer has Android platform tools (adb) and the phone has USB debugging on, X Omnicron sets up the cable link itself and prefers it over Wi-Fi. An existing Wi-Fi session moves to the cable when it's plugged in.
- Optional connection password for pairing new devices. Stored only as a salted PBKDF2 hash (600,000 rounds), sealed with Windows DPAPI or the Android Keystore, and checked with a challenge bound to the encrypted connection, so it is never sent. Five wrong tries lock pairing for 30 seconds, doubling up to 15 minutes. Trusted devices reconnect without it.

**Everyday use**
- Share from any Android app: choose X Omnicron in the Share menu to send photos, files, text or a link to a connected computer. Files go as a normal transfer; text and links as a message.
- Messages: send text and links between your devices. A link opens only when you click "Open link"; "Copy" puts the text on the clipboard. Messages are kept in memory only and are gone when the app closes. Allowed by default; can be set to Ask or Blocked per device.
- Phone notifications on the computer (opt-in): on the phone, allow "See this device's notifications" for a computer and give X Omnicron Android's notification access. New notifications then show on that computer while it is connected, and can be dismissed from there. Ongoing (music, navigation), secret and X Omnicron's own notifications are not sent; nothing is stored on the computer.
- The computer app can keep running in the system tray when its window is closed, so the phone can still reach it, and (installed Windows app) start when you sign in, without opening the window. Opening X Omnicron again brings back the running window instead of starting a second copy.

**Security**
- Encrypted storage: private keys, trusted devices, settings, the connection history, saved transfer state and the transfer history (device names, file names, folders) are encrypted with AES-256-GCM. The key is sealed with Windows DPAPI (tied to your Windows account) or the Android Keystore (tied to the phone). On macOS and Linux there is no key store integration yet: the key is kept in an owner-only file, which keeps copied files unreadable but not from someone signed in as you. Data from earlier versions is encrypted the first time this version starts; going back to an older version afterwards means pairing devices again.
- Per-device permissions, each independent: Allowed, Ask every time, or Blocked (files, messages, clipboard, notifications, screen, mouse, keyboard).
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
- Browsing another device's files remotely is not available.
