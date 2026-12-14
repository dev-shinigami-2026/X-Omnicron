# Putting X Omnicron on GitHub

This project is ready to upload as it is. Once it is on GitHub, GitHub builds the app for Windows,
macOS, Linux and Android by itself, tests each package, and puts the ones that pass on the
repository's **Releases** page for anyone to download. Nothing has to be configured on GitHub.

## First time (about 5 minutes, then 20–30 minutes of waiting)

1. **Install Git for Windows** if you don't have it: https://git-scm.com/download/win (keep the
   default options).
2. **Create the repository on GitHub**, signed in as your account:
   - Open https://github.com/new
   - Repository name: `X-Omnicron`
   - Choose **Public** (free unlimited build minutes, and anyone can download the app)
   - Leave **Add a README**, **.gitignore** and **license** turned off
   - Press **Create repository**
3. **Hide your email** (once): open https://github.com/settings/emails and turn on
   **Keep my email addresses private** and **Block command line pushes that expose my email**.
4. **Double-click `PUBLISH-TO-GITHUB.cmd`** in the project folder. It checks everything, shows
   what it is about to upload, and uploads it. The first time, a GitHub sign-in window opens:
   sign in there (the script never sees your password).
   If it says GitHub has a different history, type `YES`: this replaces the old copy on GitHub
   (the one with the old name and email) with the one on your PC.
5. **Watch the build**: the script opens the repository's **Actions** tab. A full build takes
   20–30 minutes. Each system is a separate line; green ✓ means it passed.
6. **Your download page**: when the build finishes, open the **Releases** link on the right side
   of the repository page. The release `v0.2.0 (test build)` lists every installer that passed,
   with a table saying which file is for which system. The README on the front page links to it.

## Every later update

Double-click `PUBLISH-TO-GITHUB.cmd` again. It saves your changes, uploads them, and GitHub
rebuilds and replaces the test build of the current version.

**A new version number**: change `APP_VERSION` in `core/src/main/kotlin/xo/core/Model.kt`
(for example `0.2.0` → `0.3.0`) and add what changed to
`X-Omnicron-Distribution/Documentation/RELEASE-NOTES.md`. The next upload creates `v0.3.0`.

**From test build to a final release**: once you have tried the downloads on real devices, open the
release on GitHub → ✏️ **Edit** → turn off **Set as a pre-release** → **Update release**. A final
release is never changed by later uploads; the next upload needs a new version number.

## What is and isn't uploaded

- Uploaded: the source code, the build instructions (`.github/workflows`) and the documentation.
- Never uploaded: build output, the installers in `X-Omnicron-Distribution` (GitHub builds its
  own), signing keys and passwords (`*.jks`, `*.pfx`, `*.p12`), and backup branches. This is
  set in `.gitignore` and in the script.

Please use the script rather than dragging the folder onto the GitHub website: the website
accepts at most 100 files at a time and would also take the large build folders.

## What you get without any setup

| System | Files | Notes |
| --- | --- | --- |
| Windows x64 and ARM64 | `.exe`, `.msi` | Not code-signed: Windows shows "Windows protected your PC" → **More info → Run anyway** |
| macOS Apple silicon and Intel | `.dmg` | Not notarised: right-click the app → **Open** the first time |
| Linux x64 and ARM64 | `.deb`, `.rpm`, `.AppImage` | |
| Android | `…-Android-test.apk` | Signed with a temporary key made by the build. Each test build has a different key, so uninstall the old app before installing a newer test build |
| iOS / iPadOS | — | Not available: there is no iOS app |

If one system fails to build or fails its install test, the others are still published and the
release text says what is missing. Open the failed line in **Actions** to see why.

## Optional: signing (removes the warnings)

Add these under the repository's **Settings → Secrets and variables → Actions → New repository
secret**. Each one is used only by the build and never appears in the code or the logs. Keep the
key files themselves outside this folder, and never commit them.

- **Android, so updates install over each other**: create a key once with Android Studio
  (*Build → Generate Signed App Bundle or APK → Create new*) and keep it safe. Then add
  `ANDROID_KEYSTORE_BASE64` (the `.jks` file as Base64:
  `[Convert]::ToBase64String([IO.File]::ReadAllBytes("C:\path\to\key.jks")) | Set-Clipboard`),
  `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Releases then contain
  `…-Android.apk` instead of the test APK.
- **Windows** (a paid code-signing certificate): `WINDOWS_CERT_PFX_BASE64`, `WINDOWS_CERT_PASSWORD`.
- **macOS** (Apple Developer Program): `MACOS_CERT_P12_BASE64`, `MACOS_CERT_PASSWORD`,
  `MACOS_SIGNING_IDENTITY`, and for notarisation `APPLE_ID`, `APPLE_APP_PASSWORD`, `APPLE_TEAM_ID`.

## Optional: make the page look finished

On the repository page, click ⚙️ next to **About**: add a description (for example *Connect your
computers and phones directly. No cloud, no account.*), and topics such as `file-transfer`,
`offline`, `kotlin`, `compose-multiplatform`. Without a license file, others may download and use
the app but not reuse the code; add one with **Add file → Create new file → `LICENSE`** if you want
to allow that.
