# X Omnicron

**One Ecosystem. All Your Devices. Zero Internet Dependency.**

X Omnicron connects your computers and phones directly, over your own Wi-Fi, a phone hotspot or a
USB cable. There is no account, no cloud server and no internet connection involved: your files,
messages and screen go straight from one of your devices to another, encrypted.

## Download

**[⬇ Download the latest version](../../releases)** and pick the file for your system:

| Your system | File to download |
| --- | --- |
| Windows 10 / 11 (most PCs) | `…-Windows-x64.exe` |
| Windows 11 on ARM (Snapdragon PCs) | `…-Windows-arm64.exe` |
| Android 8.0 and newer | `…-Android.apk` or `…-Android-test.apk` |
| Mac with Apple silicon (M1 and later) | `…-macOS-arm64.dmg` |
| Mac with Intel processor | `…-macOS-x64.dmg` |
| Ubuntu, Debian, Linux Mint | `…-Ubuntu-Debian-x64.deb` |
| Fedora, RHEL, openSUSE | `…-Fedora-x64.rpm` |
| Any other Linux | `…-Linux-x64.AppImage` |

Step-by-step installation for each system:
[INSTALLATION.md](X-Omnicron-Distribution/Documentation/INSTALLATION.md). What each system can do and
how it was tested: [SUPPORTED-PLATFORMS.md](X-Omnicron-Distribution/Documentation/SUPPORTED-PLATFORMS.md).

Every download is built and tested automatically by GitHub from the code in this repository. A
package is only published after it was installed and started on a clean machine of that system.
The current downloads are **test builds (pre-release)**: not every system has been tried by a person
yet. iOS and iPadOS are not available (there is no iOS app yet).

**Checked before publishing:** every file is scanned for malware, and GitHub signs a proof that it
was built from this repository's code (a *build provenance attestation*); the release page shows
both, and [INSTALLATION.md](X-Omnicron-Distribution/Documentation/INSTALLATION.md#check-the-download-optional)
explains how to check a download yourself. The installers are not yet signed with a paid publisher
certificate, so Windows may show "Windows protected your PC" (**More info → Run anyway**) and
macOS may ask you to right-click → **Open** the first time.

## What it does

- **Finds your devices by itself** on the same network or over a USB cable. No IP addresses to type.
- **Pairing you confirm on both screens**: both devices show the same 6-digit code. An optional
  connection password can be required for new devices.
- **File transfer** in both directions, with large files, folders, pause and resume, and a history.
- **Messages** between your devices, and **Share from any Android app** to your computer.
- **Phone notifications on the computer** (opt-in on the phone).
- **Shared clipboard**, **remote control** (mouse and keyboard) and the **phone as a second screen**.
- **Security Center**: per-device permissions (Allowed, Ask every time, Blocked), active sessions,
  alerts and a tamper-evident connection history.
- **Runs in the background** in the system tray, and can start when you sign in to Windows.

## Privacy and security

- Every connection is encrypted and authenticated (TLS 1.3 with keys pinned at pairing).
- Everything stored on the device (keys, trusted devices, settings, history) is encrypted with
  AES-256-GCM. The key is sealed by Windows DPAPI or the Android Keystore. On macOS and Linux it is
  kept in an owner-only file.
- Nothing is sent to the internet, and there are no accounts.

No software can promise to be completely secure; the release notes list the known limits.

## Code signing policy

The project is applying for free code signing provided by SignPath.io, certificate by SignPath
Foundation. Until the application is accepted and this section says otherwise, the Windows
installers are **not** signed.

When signing starts, only files built by this repository's GitHub Actions workflow
(`.github/workflows/build.yml`) from the code in this repository are signed, and every release
is approved by hand before it is signed.

Team roles:

- Committers and reviewers: [dev-shinigami-2026](https://github.com/dev-shinigami-2026)
- Approvers: [dev-shinigami-2026](https://github.com/dev-shinigami-2026)

Privacy policy: this program will not transfer any information to other networked systems unless
specifically requested by the user or the person installing or operating it. In detail: while it
runs, it announces this device's name on the local network so your other devices can find it.
Files, messages, the clipboard, the screen and phone notifications go only to devices you have
paired, and only when you use those features. Nothing is sent to the internet.

## Connecting a phone and a computer

1. Put both on the same Wi-Fi, or turn on the phone's hotspot and join it from the computer.
   Internet access isn't needed.
2. Open X Omnicron on both. On Windows, **allow it through the firewall on private networks**
   the first time.
3. The other device appears by itself. Press **Pair**, check that the codes match on both
   screens, and confirm on both.

Guest and public Wi-Fi networks often block device-to-device traffic; a hotspot avoids that.

## Building from source

Requirements: JDK 17 or newer. The Android app also needs the Android SDK.

```powershell
.\gradlew.bat :core:test          # tests: pairing, encryption, transfers, messages, streaming
.\gradlew.bat :desktop:run        # run the computer app
.\gradlew.bat :android:assembleDebug
powershell -ExecutionPolicy Bypass -File tools\make-distribution.ps1   # Windows and Android packages
```

On Linux and macOS use `./gradlew` instead of `.\gradlew.bat`.

| Folder | Contents |
| --- | --- |
| `core/` | Shared Kotlin library: discovery, pairing, encryption, transfers, messages, streaming |
| `desktop/` | Computer app for Windows, macOS and Linux (Compose for Desktop) |
| `android/` | Android app (Jetpack Compose) |
| `.github/workflows/` | Builds, tests and publishes every package |
| `X-Omnicron-Distribution/` | Installation guide, release notes, supported platforms |

## License

X Omnicron is open source under the [MIT License](LICENSE).
