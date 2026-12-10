# X Omnicron — packages for every system

One folder per operating system. Pick yours, then follow `Documentation/INSTALLATION.md`.

| Folder | What goes there | How it's made |
| --- | --- | --- |
| `Windows/` | `X-Omnicron-Windows-x64.msi` and `.exe` (Windows 10/11, 64-bit Intel/AMD) | Built on Windows: `tools\make-distribution.ps1` |
| `Windows/ARM64/` | Windows on ARM installers | GitHub Actions (Windows ARM runner) |
| `Android/` | `X-Omnicron-Android.apk` (Android 8 or later) | `tools\make-distribution.ps1`. Without the release key it's the debug-signed build, named so: for testing only |
| `Linux/Ubuntu-Debian/` | `.deb` | GitHub Actions (Ubuntu) |
| `Linux/Fedora/` | `.rpm` | GitHub Actions (Ubuntu + Fedora container) |
| `Linux/AppImage/` | `.AppImage` (most distributions) | GitHub Actions |
| `Linux/ARM64/` | `.deb`, `.rpm`, `.AppImage` for ARM64 | GitHub Actions (ARM runner) |
| `macOS/Apple-Silicon/`, `macOS/Intel/` | `.dmg` | GitHub Actions (macOS runners) |
| `iOS/`, `iPadOS/` | Nothing: there is no iOS app yet | — |

Each system's package has to be built on that system, so a Windows PC can only make the Windows
x64 and Android packages. The others are built and install-tested by the GitHub workflows in
`.github/workflows/`. Once a release exists, this fills every folder from it:

```powershell
powershell -ExecutionPolicy Bypass -File tools\make-distribution.ps1 -FromRelease v0.2.0
```

`Documentation/CHECKSUMS.txt` lists the SHA-256 of every package here; check a download against it.
The installers themselves are not stored in git (they're large and rebuilt for each version).
