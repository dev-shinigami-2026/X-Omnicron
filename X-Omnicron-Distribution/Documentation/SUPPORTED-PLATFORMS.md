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
| macOS Apple silicon | `.dmg` (`.app` inside) | GitHub Actions (`macos-26`), by hand | **Not built yet.** GitHub hasn't had an Apple-silicon machine free for this project. When one is, the workflow runs the core tests on Apple silicon, checks the bundle (name, icon, architecture, local-network text), launches and removes it. |
| macOS Intel | `.dmg` | GitHub Actions (`macos-15-intel`) | **Preview.** CI: core tests, bundle checks (name, icon, architecture, local-network text), launch, remove. Not tested with other devices. Unsigned unless Apple credentials are configured. |
| iOS / iPadOS | No app. iPad: **web viewer** in Safari, served by the computer app | — | **Not tested on a real iPad.** There is no iOS app. The web viewer (see below) is covered by automated tests (certificate, HTTPS, WebSocket, pairing, permissions) and its page was tried in a desktop Chromium browser against a test pattern. |

CI runs the core test suite on Linux and Windows for every change, and on macOS for every release. Those tests pair real X Omnicron nodes over loopback and check encryption, the connection password, permissions, history integrity, file transfer, clipboard, remote control and screen streaming.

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
| Web viewer for a tablet's browser (preview, off by default) | Serves it | — (use the app) | Serves it (not tried with a tablet) | Serves it (not tried with a tablet) |
| Security Center, history, exports | Yes | Yes (no export) | Yes | Yes |
| Works without internet | Yes | Yes | Yes | Yes |

## Web viewer (iPad and other browsers): preview

With **Settings → Display and performance → Web viewer** turned on, the computer app serves a page that shows its screen in a tablet's browser, with touch as the mouse (tap, drag, hold for a right click, two fingers to scroll) and the on-screen keyboard for typing. It is meant for an iPad, which has no X Omnicron app.

- **Security:** the page comes over HTTPS from a small certificate authority made on the computer. The tablet installs it once (on an iPad, a configuration profile); it can only vouch for private network addresses and `.local` names. Its key is stored encrypted on the computer. The browser pairs like any device (the same 6-digit code, the connection password if one is set), gets its own device key that can't be copied out of the browser, and can be paused, disconnected or removed. Only devices on private networks are served, and only pages from the computer itself can open the connection.
- **What a browser can do:** see the screen, and use the mouse and keyboard if allowed. Each is a separate permission, blocked until allowed. Files, clipboard, messages and notifications stay in the apps.
- **Not yet checked:** a real iPad (installing the profile, whether iPadOS enforces the certificate's name limits, Safari's decoding speed). Until then this is a preview; the Android app is the tested way to use a tablet.
- Ports: 47824 (plain HTTP, only the setup page and the certificate) and 47823 (HTTPS, the viewer).

## Not supported

- **iOS and iPadOS apps:** no app exists. Building one needs a separate client written for iOS, a Mac with Xcode, and an Apple Developer account for signing and App Store/TestFlight distribution. An iPad can use the web viewer (above) instead.
- **32-bit systems** (Windows x86, ARMv7 Linux): the bundled Java runtime and graphics library are 64-bit only. Android 32-bit ARM devices are supported by the APK.
- **Bluetooth and Wi-Fi Direct** discovery are not implemented on any platform.
