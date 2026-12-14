# Installing X Omnicron

X Omnicron connects your own devices directly: over the same Wi-Fi, a phone or laptop hotspot, or a USB cable. You don't need an account or an internet connection to use it, only to download it.

Download from the **Releases** page of this repository (right side of the repository's front page → *Releases* → the newest version → *Assets*).

## 1. Find your file

| You have | Download |
| --- | --- |
| A Windows 10 or 11 PC (most PCs) | `X-Omnicron-vX.Y.Z-Windows-x64.exe` |
| A Windows PC managed by IT | `X-Omnicron-vX.Y.Z-Windows-x64.msi` |
| A Windows 11 PC with a Snapdragon (ARM) processor | `X-Omnicron-vX.Y.Z-Windows-arm64.exe` |
| An Android phone or tablet | `X-Omnicron-vX.Y.Z-Android.apk` (or `…-Android-test.apk` in test builds) |
| Ubuntu, Debian, Linux Mint, Pop!_OS | `X-Omnicron-vX.Y.Z-Ubuntu-Debian-x64.deb` |
| Fedora, RHEL, Rocky, AlmaLinux | `X-Omnicron-vX.Y.Z-Fedora-x64.rpm` |
| Any other Linux, or an older Ubuntu/Debian | `X-Omnicron-vX.Y.Z-Linux-x64.AppImage` |
| A Mac with Apple silicon (M1, M2, M3, M4…) | `X-Omnicron-vX.Y.Z-macOS-arm64.dmg` (not built yet) |
| A Mac with an Intel processor | `X-Omnicron-vX.Y.Z-macOS-x64.dmg` |
| iPhone or iPad | No app. An iPad can use the web viewer in Safari (preview, see below) |

A file that isn't listed on a release did not pass its build or tests for that version.

### x64 or ARM64?

These are two families of processors. A program is built for one of them.

- **x64** (also called x86-64, AMD64 or Intel 64): almost every Windows PC and most Linux PCs, and Macs from before late 2020.
- **ARM64** (also called AArch64): Apple silicon Macs, Windows PCs with Snapdragon processors, Raspberry Pi 4/5 with a 64-bit system, and some Linux laptops and servers.

How to check:
- **Windows:** Settings → System → About → *System type* says "x64-based processor" or "ARM-based processor".
- **Mac:** Apple menu → About This Mac. "Chip: Apple M…" means Apple silicon (arm64); "Processor: Intel" means x64.
- **Linux:** run `uname -m` in a terminal: `x86_64` means x64, `aarch64` means ARM64.

### Check the download (optional)

Before anything is published, every package is scanned for malware (ClamAV, with current
signatures), and GitHub signs a *build provenance attestation*: proof that the file was built by
this project's public build, from the published source code, and not changed afterwards. The
release page shows the scan result.

**With apps (no commands):**
1. Open the release page and find `CHECKSUMS.txt`: it lists one long code (SHA-256) per file.
2. Get your file's code. Windows: with the free 7-Zip installed, right-click the file → **7-Zip →
   CRC SHA → SHA-256**. macOS and Linux: use the command below.
3. The code for your file must match its line in `CHECKSUMS.txt` exactly.
4. Optional: upload the file to https://www.virustotal.com to have it checked by many antivirus
   programs at once.

**With commands:**
- Checksum, Windows (PowerShell): `Get-FileHash .\X-Omnicron-…exe` · macOS: `shasum -a 256 X-Omnicron-…dmg` · Linux: `sha256sum X-Omnicron-…`
- Proof of origin (needs the [GitHub CLI](https://cli.github.com)):
  `gh attestation verify X-Omnicron-…exe --repo dev-shinigami-2026/X-Omnicron`
  It must report that the file was built by `.github/workflows/build.yml` of this repository.

## 2. Install

### Windows

1. Open the `.exe` (or `.msi`).
2. If Windows SmartScreen says it protected your PC: choose **More info → Run anyway**. This appears for installers that aren't signed with a purchased code-signing certificate; check the checksum first if you're unsure.
3. Follow the steps. X Omnicron installs for your Windows account only (no administrator needed) and adds a Start menu entry and a desktop shortcut.
4. On first start, when Windows Firewall asks, allow X Omnicron on **Private networks**. Without this, other devices can't find or reach the computer.

**Requirements:** Windows 10 or 11, 64-bit. About 300 MB of disk space.

### Android

1. Open the `.apk` on the phone (from Downloads, or send it from the computer app: Settings → About and downloads → Send to your phone).
2. Android asks to allow installing apps from that source (for example your browser or Files app). Allow it, go back, and tap **Install**.
3. Open X Omnicron and allow notifications, so transfers continue with the screen off.

**Requirements:** Android 8.0 or later.

### Ubuntu and Debian

Double-click the `.deb` to open it in the software installer, or in a terminal:

```
sudo apt install ./X-Omnicron-vX.Y.Z-Ubuntu-Debian-x64.deb
```

Start it from the applications menu ("X Omnicron"). The `.deb` is built on Ubuntu 24.04; on older releases (Ubuntu 22.04, Debian 12) use the AppImage if `apt` reports missing dependencies.

### Fedora (and other RPM-based systems)

```
sudo dnf install ./X-Omnicron-vX.Y.Z-Fedora-x64.rpm
```

openSUSE names some libraries differently, so this package may not install there; use the AppImage instead.

### Other Linux distributions (AppImage)

```
chmod +x X-Omnicron-vX.Y.Z-Linux-x64.AppImage
./X-Omnicron-vX.Y.Z-Linux-x64.AppImage
```

If it says FUSE is missing, install `libfuse2` (Ubuntu: `sudo apt install libfuse2t64`), or run it with `--appimage-extract-and-run`.

**Linux firewall:** if devices can't find each other, allow TCP port 47821 and UDP ports 47820 and 5353 (mDNS) on your local network, for example `sudo ufw allow 47820/udp`, `sudo ufw allow 5353/udp` and `sudo ufw allow 47821/tcp`.

### macOS

1. Open the `.dmg` and drag **X Omnicron** to **Applications**.
2. Open it from Applications. If macOS says it can't check the app for malicious software (releases built without an Apple Developer ID are not notarised): open **System Settings → Privacy & Security**, scroll down and choose **Open Anyway**. If macOS says the app is damaged, run `xattr -dr com.apple.quarantine "/Applications/X Omnicron.app"` in Terminal, then open it again.
3. Allow **Local Network** access when asked; without it, devices can't be found.
4. To share this Mac's screen or let a phone control it, allow X Omnicron in **System Settings → Privacy & Security → Screen Recording** and **Accessibility**.

**Requirements:** a recent macOS (built and launch-tested on macOS 15; older versions are untested). Use the arm64 file on Apple silicon and the x64 file on Intel Macs.

### iOS and iPadOS

There is no X Omnicron app for iPhone or iPad yet. An iOS app would have to be built with Xcode, signed with an Apple Developer account and distributed through the App Store or TestFlight; Apple doesn't allow installing it any other way. See `../iOS/Distribution-Information/README.md`.

**iPad as a screen for the computer (web viewer, preview, not yet tested on a real iPad).** Nothing is installed from an app store:

1. On the computer: **Settings → Display and performance → Web viewer** → turn it on. A QR code appears. If Windows asks whether X Omnicron may use private networks, allow it.
2. Put the iPad on the same Wi-Fi or hotspot. Open the **Camera**, point it at the QR code and tap the link (or type the setup address shown under the code into Safari).
3. One-time setup, as the page explains: tap **Download the profile** → **Allow** → **Close**. Open **Settings** → **Profile Downloaded** → **Install** → enter the passcode → **Install**. Then **Settings → General → About → Certificate Trust Settings** → turn on **X Omnicron local CA (your computer's name)**. iPadOS calls the profile "Not Verified" because it is made by your computer, not bought from a certificate company.
4. Optional check: in **Settings → General → VPN & Device Management** → the profile → **More Details**, the SHA-256 fingerprint must start with the digits shown under the QR code on the computer.
5. Tap **Open the web viewer**. Check that the iPad and the computer show the same 6-digit code, and confirm on both.
6. On the computer, under **Devices** → the iPad → **What … may do here**, allow **See this screen**, and **Control the mouse** / **Type on the keyboard** if the iPad should control it.

Tip: in Safari, **Share → Add to Home Screen** keeps the viewer one tap away. To stop trusting the computer, remove the profile in **Settings → General → VPN & Device Management**.

## 3. Connect your devices

1. Install X Omnicron on two devices and open it on both.
2. Put them on the same Wi-Fi or hotspot, or connect an Android phone to the computer with a USB cable (needs [Android platform tools](https://developer.android.com/tools/releases/platform-tools) on the computer and USB debugging on the phone).
3. The other device appears under *Available nearby*. Choose **Pair**, check that both screens show the same 6-digit code, and confirm on both.

No internet connection is needed for any of this, including discovery, pairing, file transfer, clipboard, screen mirroring, second monitor and remote control.

## Upgrading

Install the newer version over the old one. Paired devices, permissions, history and settings are kept.
- **Windows:** run the new installer; it replaces the installed version.
- **Android:** install the new APK over the old one. It must be signed with the same key; if Android reports a conflict, the old app came from a different build and must be uninstalled first (this removes its pairings). Test builds (`…-Android-test.apk`) each use a different temporary key, so always uninstall the old test build first.
- **Linux:** install the new `.deb`/`.rpm` the same way; for the AppImage, replace the file.
- **macOS:** drag the new app to Applications and choose Replace.

## Uninstalling

- **Windows:** Settings → Apps → Installed apps → X Omnicron → Uninstall.
- **Android:** long-press the app icon → App info → Uninstall.
- **Ubuntu/Debian:** `sudo apt remove xomnicron`. **Fedora:** `sudo dnf remove xomnicron`. **AppImage:** delete the file.
- **macOS:** drag X Omnicron from Applications to the Bin.

Your device identity, pairings and history stay on the computer after uninstalling, so a reinstall keeps its pairings. To remove them too, delete:
- Windows: `%APPDATA%\XOmnicron`
- macOS: `~/Library/Application Support/XOmnicron`
- Linux: `~/.local/share/xomnicron` (or `~/.xomnicron` if an earlier version created it)

Received files are in `Downloads/X Omnicron` unless you chose another folder.

## Troubleshooting

| Problem | Try |
| --- | --- |
| Devices don't see each other | Same Wi-Fi or hotspot on both? Some public and guest networks block devices from seeing each other: use a phone hotspot instead. Allow X Omnicron through the firewall (private networks). On macOS allow Local Network. |
| USB cable isn't used | Install Android platform tools (adb) on the computer, turn on USB debugging on the phone, and accept the "Allow USB debugging" prompt on the phone. The computer's Settings → Devices and connections shows the USB status. |
| "Wrong password" when pairing | The other device has a connection password; ask its owner. After 5 wrong tries pairing is locked for a while. |
| Screen sharing is black on Linux | Wayland sessions don't let apps capture the screen this way; log in with an "Xorg" / "X11" session. |
| Remote control does nothing on macOS | Allow X Omnicron in Privacy & Security → Accessibility, then restart it. |
| The Windows installer is blocked | See the SmartScreen note above; check the file's SHA-256 against `CHECKSUMS.txt`. |
