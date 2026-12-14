# Contributing to X Omnicron

Thanks for helping! Bug reports, ideas and pull requests are all welcome.

## Reporting a bug or asking for a feature

Open an [issue](https://github.com/dev-shinigami-2026/X-Omnicron/issues/new/choose) and pick
**Bug report** or **Feature request**. For security problems, follow [SECURITY.md](SECURITY.md)
instead: never in a public issue.

## Building and testing

Requirements: JDK 17 or newer; the Android app also needs the Android SDK.

```powershell
.\gradlew.bat :core:test             # tests: pairing, encryption, transfers, streaming
.\gradlew.bat :desktop:run           # run the computer app
.\gradlew.bat :android:assembleDebug # build the Android app
```

On Linux and macOS use `./gradlew`. Without the Android SDK, add `-Pxo.skipAndroid=true`.

| Folder | Contents |
| --- | --- |
| `core/` | Shared Kotlin library: discovery, pairing, encryption, transfers, streaming |
| `desktop/` | Computer app for Windows, macOS and Linux (Compose for Desktop) |
| `android/` | Android app (Jetpack Compose) |
| `.github/workflows/` | Builds, tests and releases every package |

## Pull requests

1. Fork the repository and create a branch from `main`.
2. Keep each pull request to one change, and add or update tests in `core/src/test` when you
   change behaviour.
3. Run `.\gradlew.bat :core:test` before pushing. The **Build** workflow then builds, installs and
   starts the app on every system; it must be green.
4. Code style: Kotlin's official style (`kotlin.code.style=official`).
5. Commit messages: a short summary line (e.g. `Linux: …`, `CI: …`), then what changed and why.
6. Never commit passwords, keys, certificates or other secrets.

By contributing, you agree that your contribution is licensed under the project's
[MIT License](LICENSE).
