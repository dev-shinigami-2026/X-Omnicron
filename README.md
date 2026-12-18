<p align="center">
  <img src="docs/readme/banner.svg" width="100%" alt="X Omnicron: One Ecosystem. All Your Devices. Zero Internet Dependency.">
</p>

<p align="center">
  <img src="docs/readme/pills.svg" width="760" alt="No cloud, no account · TLS 1.3 encrypted · AES-256 storage · Wi-Fi, hotspot or USB · Open source, MIT">
</p>

<p align="center">
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/releases/latest"><img src="https://img.shields.io/github/v/release/dev-shinigami-2026/X-Omnicron?style=flat-square&label=release&color=4F5BEA" alt="Latest release"></a>
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/dev-shinigami-2026/X-Omnicron/build.yml?branch=main&style=flat-square&label=build" alt="Build status"></a>
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/releases"><img src="https://img.shields.io/github/downloads/dev-shinigami-2026/X-Omnicron/total?style=flat-square&color=B93A0B" alt="Downloads"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/dev-shinigami-2026/X-Omnicron?style=flat-square&color=2E9E6A" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/platforms-Windows%20%C2%B7%20macOS%20%C2%B7%20Linux%20%C2%B7%20Android-555?style=flat-square" alt="Platforms: Windows, macOS, Linux, Android">
</p>

<p align="center">
  <a href="#-download"><b>📥 Download</b></a> &nbsp;·&nbsp;
  <a href="#-what-it-does"><b>✨ Features</b></a> &nbsp;·&nbsp;
  <a href="#-connect-a-phone-and-a-computer"><b>🔗 Connect</b></a> &nbsp;·&nbsp;
  <a href="#-privacy-and-security"><b>🔒 Security</b></a> &nbsp;·&nbsp;
  <a href="#-build-from-source"><b>🧰 Build</b></a>
</p>

<p align="center">
  X Omnicron connects your computers and phones <b>directly</b>, over your own Wi-Fi, a phone hotspot
  or a USB cable.<br>No account, no cloud server, no internet: your files, messages and screen go
  straight from one of your devices to another, <b>encrypted</b>.
</p>

<p align="center"><img src="docs/readme/divider.svg" width="100%" alt=""></p>

## 📥 Download

<p align="center">
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/releases"><img src="docs/readme/dl-windows.svg" width="300" alt="Download for Windows"></a>
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/releases"><img src="docs/readme/dl-macos.svg" width="300" alt="Download for macOS"></a>
  <br>
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/releases"><img src="docs/readme/dl-linux.svg" width="300" alt="Download for Linux"></a>
  <a href="https://github.com/dev-shinigami-2026/X-Omnicron/releases"><img src="docs/readme/dl-android.svg" width="300" alt="Download for Android"></a>
</p>

On the [releases page](https://github.com/dev-shinigami-2026/X-Omnicron/releases), pick the file for your system:

| | Your system | File to download |
| :---: | --- | --- |
| 🟦 | Windows 10 / 11 (most PCs) | `…-Windows-x64.exe` |
| 🟦 | Windows 11 on ARM (Snapdragon PCs) | `…-Windows-arm64.exe` |
| 🟧 | Android 8.0 and newer | `…-Android.apk` or `…-Android-test.apk` |
| 🟪 | Mac with Apple silicon (M1 and later) | `…-macOS-arm64.dmg` (not built yet, see below) |
| 🟪 | Mac with Intel processor | `…-macOS-x64.dmg` |
| 🟩 | Ubuntu, Debian, Linux Mint | `…-Ubuntu-Debian-x64.deb` |
| 🟩 | Fedora, RHEL | `…-Fedora-x64.rpm` |
| 🟩 | Any other Linux | `…-Linux-x64.AppImage` |

📘 Step-by-step installation for each system:
[INSTALLATION.md](X-Omnicron-Distribution/Documentation/INSTALLATION.md) &nbsp;·&nbsp; 🧪 What each
system can do and how it was tested:
[SUPPORTED-PLATFORMS.md](X-Omnicron-Distribution/Documentation/SUPPORTED-PLATFORMS.md)

> [!NOTE]
> Every download is built and tested automatically by GitHub from the code in this repository. A
> package is only published after it was installed and started on a clean machine of that system.
> No Apple-silicon Mac package yet: GitHub hasn't had an Apple-silicon build machine free for this
> project so far. It will be added once one is.
> What's new in each version: [CHANGELOG.md](CHANGELOG.md). There is no iOS app; an iPad can use
> the new **web viewer** in Safari to show and control the computer's screen (preview, not yet
> tested on a real iPad).

> [!IMPORTANT]
> **Checked before publishing:** every file is scanned for malware, and GitHub signs a proof that it
> was built from this repository's code (a *build provenance attestation*). The release page shows
> both, and [INSTALLATION.md](X-Omnicron-Distribution/Documentation/INSTALLATION.md#check-the-download-optional)
> explains how to check a download yourself. The installers are not yet signed with a publisher
> certificate, so Windows may show "Windows protected your PC" (**More info → Run anyway**) and
> macOS may ask you to right-click → **Open** the first time.

## ✨ What it does

<table>
  <tr>
    <td width="33%" valign="top">
      <h3>📡 Finds devices itself</h3>
      On the same network or over a USB cable. No IP addresses to type.
    </td>
    <td width="33%" valign="top">
      <h3>🔢 Pairing you confirm</h3>
      Both devices show the same 6-digit code. An optional connection password can be required for new devices.
    </td>
    <td width="33%" valign="top">
      <h3>📁 File transfer</h3>
      Both directions, large files and folders, pause and resume, with a history.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <h3>💬 Messages &amp; Share</h3>
      Chat between your devices, and <b>Share</b> from any Android app straight to your computer.
    </td>
    <td valign="top">
      <h3>🔔 Phone notifications</h3>
      See your phone's notifications on the computer (opt-in on the phone).
    </td>
    <td valign="top">
      <h3>📋 Shared clipboard</h3>
      Copy on one device, paste on another.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <h3>🖱️ Remote control</h3>
      Use your phone as the computer's mouse and keyboard.
    </td>
    <td valign="top">
      <h3>🖥️ Second screen</h3>
      Turn your phone into an extra monitor for your computer.
    </td>
    <td valign="top">
      <h3>🛡️ Security Center</h3>
      Per-device permissions (Allowed, Ask every time, Blocked), active sessions, alerts and a tamper-evident history.
    </td>
  </tr>
</table>

🌙 It **runs in the background** in the system tray, and can start when you sign in to Windows.

## 🔗 Connect a phone and a computer

```mermaid
flowchart LR
    PC["💻 Computer"] <-->|"📶 same Wi-Fi"| PH["📱 Phone"]
    PC <-->|"📡 phone hotspot"| PH
    PC <-->|"🔌 USB cable"| PH
    classDef pc fill:#4F5BEA,stroke:#9BA3FF,color:#FFFFFF
    classDef ph fill:#B93A0B,stroke:#FF9F6B,color:#FFFFFF
    class PC pc
    class PH ph
```

Whichever way you choose, the connection is encrypted and goes straight between the two devices.

1. 📶 Put both on the same Wi-Fi, or turn on the phone's hotspot and join it from the computer.
   Internet access isn't needed.
2. 🚀 Open X Omnicron on both. On Windows, **allow it through the firewall on private networks**
   the first time.
3. 🤝 The other device appears by itself. Press **Pair**, check that the codes match on both
   screens, and confirm on both.

> [!TIP]
> Guest and public Wi-Fi networks often block device-to-device traffic. A phone hotspot avoids that.

## 🔒 Privacy and security

| | |
| :---: | --- |
| 🔐 | Every connection is encrypted and authenticated (TLS 1.3 with keys pinned at pairing). |
| 🗄️ | Everything stored on the device (keys, trusted devices, settings, history) is encrypted with AES-256-GCM. The key is sealed by Windows DPAPI or the Android Keystore. On macOS and Linux it is kept in an owner-only file. |
| 🚫 | Nothing is sent to the internet, and there are no accounts. |

No software can promise to be completely secure; the release notes list the known limits.

## Code signing policy

The Windows installers are **not** code-signed yet, so Windows may show an "Unknown publisher"
warning: click **More info**, then **Run anyway**. You can check that a download is genuine with
the release's `CHECKSUMS.txt` and GitHub build attestations. The project plans to apply again for
free open-source code signing once it is more widely used.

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

## 🧰 Build from source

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
| 🧩 `core/` | Shared Kotlin library: discovery, pairing, encryption, transfers, messages, streaming |
| 🖥️ `desktop/` | Computer app for Windows, macOS and Linux (Compose for Desktop) |
| 📱 `android/` | Android app (Jetpack Compose) |
| ⚙️ `.github/workflows/` | Builds, tests and releases every package |
| 📦 `X-Omnicron-Distribution/` | Installation guide, release notes, supported platforms |

## 🤝 Contributing

Bug reports, ideas and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md).
Found a security problem? Please report it privately as described in [SECURITY.md](SECURITY.md),
not in a public issue. How a version is published: [RELEASING.md](RELEASING.md).

## 📄 License

X Omnicron is open source under the [MIT License](LICENSE).

<p align="center"><img src="docs/readme/divider.svg" width="100%" alt=""></p>

<p align="center">
  <sub><b>X Omnicron</b> · your devices, talking to each other, and nobody else.</sub>
</p>
