# X Omnicron

**One Ecosystem. All Your Devices. Zero Internet Dependency.**

X Omnicron connects computers, phones and tablets into one local ecosystem. Devices talk
directly over the local network (Wi-Fi, hotspot, USB tethering). There are no cloud servers,
no accounts, no external APIs, and nothing ever contacts the internet.

## Status

| Stage | Scope | Status |
|---|---|---|
| 1. Foundation | Discovery, secure pairing, device management, connection management | **Implemented.** Automated tests pass; still needs testing with a real phone |
| 2. File transfer | Bidirectional files/folders, large files, progress, pause/resume, history | Not started |
| 3. Device interaction | Shared clipboard, remote file explorer, remote control | Not started |
| 4. Second screen | Mirroring, touch input, true extended display | Not started |
| 5. Ecosystem expansion | Notifications, more transports, Linux/macOS/iOS | Not started |

Platforms: **Windows** (desktop app) and **Android** (8.0+). Features are only claimed for a
platform once they work there.

## What Stage 1 does

- **Discovery**: every device broadcasts a small UDP beacon on port 47820 to all local
  interfaces. Nearby devices show up within about 2 seconds. "Scan" asks them to answer immediately.
- **Manual connection**: connect by IP or `IP:port` when discovery is blocked (firewall,
  client-isolated Wi-Fi, USB).
- **Secure pairing**: on first contact both devices show the same 6-digit code, and the user
  confirms it on **both** devices. A man-in-the-middle would produce different codes on each side.
- **Encryption and authentication** for every connection:
  - Each device has a P-256 identity key. Its device ID is a fingerprint of that key, so an ID can't be impersonated.
  - Ephemeral ECDH gives fresh keys per connection (forward secrecy), HKDF-SHA256 derives the keys, and AES-256-GCM encrypts every frame.
  - Both sides prove they hold their identity key by signing the handshake transcript.
  - Trusted devices are pinned by public key, not by name or IP.
- **Key storage**: on Android the private key lives in the Android Keystore and can't be
  exported. On Windows it's in `%APPDATA%\XOmnicron\identity.key`, with an ACL that limits it
  to the current user.
- **Device management**:
  - The device list is split into Connected, Trusted · disconnected, and Available nearby.
  - You can rename this device (the new name reaches connected peers live) and give other devices local nicknames.
  - **Disconnect** keeps the trust, and auto-reconnect pauses on both sides. **Remove** revokes trust on both sides, so the device must pair again.
  - A switch turns off new pairing requests. Trusted devices can still connect.
- **Connection management**:
  - Any number of devices can be connected at the same time.
  - Each device shows its connection method (Wi-Fi, hotspot, USB tethering, Ethernet, loopback/ADB), measured round-trip time and link quality.
  - Dropped links are detected within 15 s. Trusted devices reconnect automatically when they reappear, without pairing again.
  - If both devices connect at the same moment, both sides deterministically keep the same single session.
- **Diagnostics**: lists local interfaces, IPs, listening and discovery state, and explains failures.

Every status in the UI comes from a live socket or beacon. Nothing is simulated.

## Project layout

```
core/      Pure Kotlin/JVM library shared by all platforms
  crypto/      key generation, ECDH, HKDF, signatures
  identity/    DeviceIdentity + file-backed desktop identity
  net/         SecureChannel (handshake + AES-GCM framing), interface inspection
  discovery/   UDP beacon discovery
  OmnicronNode   sessions, pairing, trust, reconnection, UI state (StateFlows)
  TrustStore     persisted trusted devices
desktop/   Windows app (Compose for Desktop)
android/   Android app (Jetpack Compose, foreground service, Keystore identity)
```

Messages after the handshake carry a type byte: `1` = control (JSON), `2` = data. The data
type is reserved for the file-transfer, screen and input streams in later stages.

## Build and run

Requirements: JDK 17+ and the Android SDK (already configured on this machine).

```powershell
# Run all core tests (real sockets: discovery, pairing, reconnect, revoke, 3-device sessions)
.\gradlew.bat :core:test

# Run the Windows app
.\gradlew.bat :desktop:run

# Build a Windows installer (MSI) into desktop\build\compose\binaries
.\gradlew.bat :desktop:packageMsi

# Build the Android APK -> android\build\outputs\apk\debug\android-debug.apk
.\gradlew.bat :android:assembleDebug

# Install on a USB-connected phone (USB debugging on)
adb install -r android\build\outputs\apk\debug\android-debug.apk
```

Run a second desktop instance on the same PC (for local testing):

```powershell
.\gradlew.bat :desktop:run --args="--data-dir=$env:TEMP\xo2 --port=47831"
```

## Connecting a phone and a PC

1. Put both on the same Wi-Fi, or turn on the phone's hotspot and join it from the PC (or the
   reverse: Windows Mobile Hotspot). Internet access isn't needed.
2. Open X Omnicron on both. The first time the Windows app runs, **allow it through the
   Windows Firewall on private networks**.
3. The other device appears under **Available nearby**. Press **Pair**, check that the codes
   match on both screens, and confirm on both.

**USB with no network at all** (USB debugging on): on the PC run `adb reverse tcp:47822 tcp:47821`.
Then, in the phone app, connect manually to `127.0.0.1:47822`. Port 47822 is needed on the phone
side because the phone app itself already listens on 47821. A paired device connects without
pairing again. The tunnel lasts until the cable is unplugged, so auto-reconnect over USB is not
remembered; run the command again after replugging.

If discovery doesn't find a device, use **Connect manually** with the IP shown on the other
device. Guest and public Wi-Fi networks often block device-to-device traffic. A hotspot avoids that.

## Known limitations (Stage 1)

- Transports: local IP networks only (LAN, hotspot, USB tethering, ADB tunnel). Wi-Fi Direct
  and Bluetooth are on the Stage 5 roadmap.
- On Windows the identity key is protected by a file ACL, not DPAPI or TPM yet.
- Discovery is IPv4 broadcast. Networks with client isolation need manual connection.
- On Android, connections and beacons are pinned to the Wi-Fi/Ethernet/USB network that reaches
  the other device, so a hotspot with no internet works even when mobile data is on. This is
  verified on a real phone (the pin is logged), but only on a hotspot that had internet: vivo
  phones ignore the setting that would fake "no internet". Still to check on a truly offline
  hotspot.
