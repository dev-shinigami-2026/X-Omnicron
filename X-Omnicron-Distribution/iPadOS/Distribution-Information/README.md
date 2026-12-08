# iPadOS: distribution information

**Status: not available.** X Omnicron has no iPadOS app yet, so no IPA is provided.

## Why there is no build

- The phone app is written for Android (Kotlin, Jetpack Compose). The shared core (discovery, pairing, encryption, transfers) is Kotlin/JVM and does not run on iOS as it is.
- An iOS/iPadOS app needs its own client: either Swift/SwiftUI, or Kotlin Multiplatform with the core ported to native code (the JVM networking and TLS code would need iOS equivalents such as Network.framework).
- It can only be built with Xcode on a Mac, and only installed on devices through Apple's channels.

## What an official release needs

1. An Apple Developer Program membership (paid, per year) and an App ID such as `com.xomnicron.ios`.
2. Distribution certificate and provisioning profile, kept in GitHub Actions secrets (never in the repository), used by a `macos` runner with Xcode.
3. Required Info.plist entries for what X Omnicron does:
   - `NSLocalNetworkUsageDescription` and `NSBonjourServices` = `_xomnicron._tcp` (finding and connecting to your devices on the local network);
   - `NSPhotoLibraryUsageDescription` / document picker for sending and saving files;
   - Multicast networking entitlement (`com.apple.developer.networking.multicast`), which Apple must approve, for local discovery broadcasts.
4. TestFlight for testing, then App Store review. iOS does not allow screen capture of other apps for sharing, or being controlled remotely, so on iPhone/iPad X Omnicron could send and receive files, share the clipboard and view/control a computer, but not share its own screen.

When an iOS project exists, the build workflow's "iOS and iPadOS" job detects it and reports that a macOS build job with signing must be added.