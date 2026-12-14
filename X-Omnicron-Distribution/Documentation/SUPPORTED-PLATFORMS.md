# Supported platforms

"Built" means a genuine package is produced. "Verified" says how far it is actually tested; a package being built does not prove every feature works on that system. The CI checks run on every build, and a package is uploaded only when its checks pass. Each release lists which packages made it.

## Status

| Platform | Package | Built by | Verified |
| --- | --- | --- | --- |
| Windows 10/11 x64 | `.exe`, `.msi` | GitHub Actions (`windows-latest`); also locally | **Real hardware:** with a Windows 11 laptop and an Android 15 phone: discovery, pairing, transfers, clipboard, mirroring, second monitor, remote control and the USB cable, over the laptop's own hotspot. The connection password and fully disconnected (no-internet) operation are covered by the automated tests, not yet on real hardware. CI: install, launch, uninstall. |
| Windows 11 ARM64 | `.exe`, `.msi` | GitHub Actions (`windows-11-arm`) | **Preview.** CI: install, launch, uninstall. Not tested with other devices. |
| Android 8.0+ | `.apk` (all ABIs in one file) | GitHub Actions; also locally | **Real hardware:** vivo V2312, Android 15. Without the project's release key, releases contain a test APK signed with a temporary key (`…-Android-test.apk`). |
| Ubuntu/Debian x64 and ARM64 | `.deb` | GitHub Actions (Ubuntu 24.04) | **Preview.** CI: install, launch on a virtual display, remove. Not tested with other devices. |
| Fedora/RHEL x64 and ARM64 | `.rpm` | GitHub Actions (built on Ubuntu, tested in a Fedora container) | **Preview.** CI: install, launch on a virtual display, remove. |
| Linux x64 and ARM64 | `.AppImage` | GitHub Actions | **Preview.** CI: launch on a virtual display. |
| macOS Apple silicon | `.dmg` (`.app` inside) | GitHub Actions (`macos-15`) | **Preview.** CI: bundle checks (name, icon, architecture, local-network text), launch, remove. Not tested with other devices. Unsigned unless Apple credentials are configured. |
| macOS Intel | `.dmg` | GitHub Actions (`macos-15-intel`) | **Preview**, as above. |
| iOS / iPadOS | — | — | **Not available.** There is no iOS app in this project. |

CI also runs the core test suite on Linux, Windows and macOS. Those tests pair real X Omnicron nodes over loopback and check encryption, the connection password, permissions, history integrity, file transfer, clipboard, remote control and screen streaming.

## Features by platform

| Feature | Windows | Android | Linux | macOS |
| --- | --- | --- | --- | --- |
| Find devices on Wi-Fi / hotspot (broadcast + mDNS) | Yes | Yes | Yes | Yes (allow Local Network) |
| USB cable to an Android phone | Yes (needs adb) | Yes (USB debugging) | Yes (needs adb) | Yes (needs adb) |
| Pairing with code, optional password | Yes | Yes | Yes | Yes |
| Password stored as salted hash | Yes, also sealed with DPAPI | Yes, also sealed with Android Keystore | Yes (hash only) | Yes (hash only) |
| Send and receive files and folders | Yes | Yes | Yes | Yes |
| Shared clipboard (text) | Yes | Yes, while the app is open (Android rule) | Yes | Yes |
| Share this screen (mirror) | Yes, GPU capture up to 120 fps | No (phones view, they don't share) | Software capture, up to 30 fps; X11 sessions only (Wayland blocks it) | Software capture, up to 30 fps; needs Screen Recording permission |
| Phone as second monitor | Yes, with a virtual display driver | Views it | Not tested | Not tested |
| Be controlled by a phone (mouse, keyboard) | Yes | No | X11 only | Needs Accessibility permission |
| Control a computer from this device | — | Yes (touchpad, keyboard) | — | — |
| Security Center, history, exports | Yes | Yes (no export) | Yes | Yes |
| Works without internet | Yes | Yes | Yes | Yes |

## Not supported

- **iOS and iPadOS:** no app exists yet. Building one needs a separate client written for iOS, a Mac with Xcode, and an Apple Developer account for signing and App Store/TestFlight distribution.
- **32-bit systems** (Windows x86, ARMv7 Linux): the bundled Java runtime and graphics library are 64-bit only. Android 32-bit ARM devices are supported by the APK.
- **Bluetooth and Wi-Fi Direct** discovery are not implemented on any platform.
