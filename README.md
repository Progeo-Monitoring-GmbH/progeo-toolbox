# progeo-toolbox

**ProGeo Toolbox** (formerly LUA Flasher) is the service app for ProGeo technicians. It runs on Android 10+ and iOS 16+ and is built from one Kotlin codebase (Kotlin Multiplatform, Compose Multiplatform).

## TL;DR

- **What it does:**
  - Flashes LUA_WLAN firmware onto smartex microBOX boards (ESP8266/NodeMCU) over USB-OTG.
  - Sets up and updates Teltonika routers (RUT241/986/901) over their web API.
  - Services M5Stack CoreS3 devices running the ProGeo MicroPython firmware.
  - Configures Rx testers (Waveshare ESP32-S3-Touch-LCD-3.49) with settings stored on the backend.
  - Configures Dragino PS-NB sensors (smartex io point sensor) for 1NCE with AT commands, with a CSV protocol.
- **App ID:** `com.progeo.toolbox` on both platforms. The Kotlin packages are `com.progeo.toolbox` as well. Users of the old app move their data with the encrypted backup (*Settings → Backup*).
- **Debug builds** install as `com.progeo.toolbox.develop` with a grey icon, next to the Play app on the same device, each with its own data. For adb, give the classes in full: `com.progeo.toolbox.develop/com.progeo.toolbox.MainActivity`.
- **Build:**
  - Android: `./gradlew assembleDebug`.
  - Tests: `./gradlew :lang:jvmTest :core:jvmTest :teltonika:jvmTest :shared:testAndroidHostTest`.
  - iOS: needs a Mac (see [iOS](#ios)).
- **Code:** the app lives in `shared/`. `app/` and `iosApp/` are thin platform layers.
- **iOS limits:** no USB, so no flashing and no M5. Routers only over Wi-Fi.

## Build

#### Requirements

- JDK 17+.
- Android SDK 36.
- `com.progeo:progeo-core` from [progeo-android-core](https://github.com/Progeo-Monitoring-GmbH/progeo-android-core) (GitHub Packages). Put a token with `read:packages` as `gpr.user` / `gpr.key` in `~/.gradle/gradle.properties`.
- To build against a local checkout of the library, add `progeo.core.dir=../progeo-android-core` to `local.properties`.

```sh
./gradlew assembleDebug                    # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug                     # onto a phone with USB debugging
./gradlew :shared:compileKotlinIosArm64    # checks the iOS code, also on Windows
```

#### Configuration

- **Version and backend URL:** `gradle.properties` (`luaflasher.versionName`, `luaflasher.versionCode`, `luaflasher.backendUrl`). They are shared by both platforms through the generated `BuildInfo`.
- **Firmware signing keys:** `keys/firmware-signing.pub.json`.
  - Keys whose ID starts with `mstack-` are accepted for M5 releases only.
  - Debug builds can add a test key with `-PextraFirmwareKeys=<file>`.

### iOS

You need a Mac with Xcode 16 and [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```sh
brew install xcodegen
cd iosApp && xcodegen && open ProGeoToolbox.xcodeproj   # set the signing team, then Run
```

- Xcode compiles the Kotlin code into the framework `Shared` with Gradle.
- Swift only hosts the app and supplies CryptoKit: Ed25519 and AES-GCM (`CryptoKitBridge.swift`).
- The App ID needs the capabilities *Hotspot Configuration* and *Access Wi-Fi Information*.
- When you raise the version in `gradle.properties`, raise it in `iosApp/project.yml` too.

### Release (Google Play)

Release builds are signed with the upload key. Keep the keystore outside the repo and point to it in `~/.gradle/gradle.properties`:

```properties
luaflasher.upload.storeFile=C:/path/to/progeo-toolbox-upload.jks
luaflasher.upload.storePassword=…
luaflasher.upload.keyAlias=upload
```

On CI, set `LUAFLASHER_UPLOAD_*` instead.

Then:

1. Run `./gradlew :app:bundleRelease`.
2. Raise `luaflasher.versionCode` before every upload.

Release builds have no developer mode. Steps, store texts and the privacy notice are in [play-store/](play-store/README.md).

## Layout

| Path | Content |
| --- | --- |
| `shared/` | The app for Android and iOS: sync, bundle store, profiles, flash wizard, serial monitor, routers, Wi-Fi measurement, M5, backup, all screens. Platform-specific code goes through `AppPlatform`; `iosMain` implements it for iOS. Tests are in `src/androidHostTest`. |
| `app/` | Android layer: `AndroidPlatform`, USB serial, router network binding, ICMP ping, foreground services, WorkManager. |
| `iosApp/` | iOS layer: SwiftUI host, CryptoKit, Info.plist, entitlements, XcodeGen project. |
| `core/` | KMP, no UI: ESP8266 ROM bootloader, NodeMCU upload, bundle and signature checks, device config, MicroPython raw REPL, M5 installer. |
| `teltonika/` | KMP: router label codes, RutOS API client, certificate pinning, firmware checks. |
| `lang/` | KMP: `tr("English", "Deutsch")`. German on a German device, English otherwise. Tests run in English. |
| `keys/` | Public firmware signing keys. |

## What iOS cannot do

| | Android | iOS |
| --- | --- | --- |
| Flash microBOX, serial monitor, M5 over USB | yes | no (iOS gives apps no access to USB-UART adapters) |
| Routers | Wi-Fi and USB Ethernet | Wi-Fi only (iOS asks once per network) |
| Wi-Fi measurement | ICMP, RSSI, link rate | TCP connect times only |
| Background work | foreground service | about 30 s: keep the app open during a router update |

## M5Stack

The CoreS3 runs the ProGeo MicroPython firmware ([m5-stack](https://github.com/Progeo-Monitoring-GmbH/m5-stack), `mPy/`). The app reaches it over native USB and the raw REPL.

- **Config QR code:** its first line is `# progeo:m5-config:1`. Scanning it under *Profiles → Scan QR code* creates an encrypted M5 profile.
- **Writing the config:** the app writes the profile's config to `/flash/progeo/config.py`. If the M5 has a config for another device, the app asks first.
- **Firmware updates:**
  - Updates come from the signed channel `mstack`.
  - The app copies changed files as `.new` and checks each one by SHA-256. Only then does it switch to the new files, so an interrupted update leaves the old firmware running.
  - The app never soft-resets the M5, because that would stop the firmware's watchdog timer.
- **Status:** not yet tested on a real CoreS3.

## Rx tester (ESP32-S3-Touch-LCD-3.49)

The Rx tester runs the firmware from [ESP32S3_LCD349_Rx](https://github.com/Progeo-Monitoring-GmbH/ESP32S3_LCD349_Rx) (2.2.0 or newer). The app manages its settings under *Profiles → Rx tester (LCD 3.49)*.

- **What a config holds:** only the settings the firmware keeps in its NVS and sets by serial command: upload server URL, bearer token, up to 5 Wi-Fi networks, mode (`werk`/`baustelle`, or leave as is). Plus the project number, which the backend needs for access checks; it is not written to the device. Calibration, measurement counter and everything in `config.h` are left alone.
- **Server:** configs are backend profiles of kind `lcd349` (`GET`/`PUT`/`DELETE v1/flasher/profiles/`). The list loads when the screen opens. A save goes to the phone first and is sent right away, or with the next sync when offline. A 409 shows both versions; the user keeps theirs or takes the server's.
- **Writing to the device:** over native USB at 115200 baud with the firmware's own commands (`server`, `token`, `wlan clear`, `wlan add`, `mode`). Each command is confirmed by its log line, then the app reads everything back. No reset, no firmware flash.
- **Code:** `core/.../lcd349/` (config, serial installer), `shared/.../lcd349/` (store, sync, USB session), `shared/.../ui/lcd349/`.
- **Status:** tested against a simulated device only, not yet on real hardware.

## Dragino PS-NB

The home screen card *Dragino PS-NB sensors* sets point sensors to the 1NCE network. The firmware is not changed. The same flow, for a PC, is `tools/dragino-ps-nb.html` (Chrome or Edge, Web Serial).

- **Cable:** USB-TTL with a Silicon Labs CP210x (vendor `10C4`) at 9600 8N1. Other adapters are ignored. Jumper on the Dragino; Dragino plug from the left GND – RX – TX, cable GND – TX – RX. No answer at all: RX and TX are swapped.
- **Per sensor:** PIN (label in the box) on its own line, then `AT+CFG` (model, firmware, IMEI), then the commands in `Dragino.COMMANDS`, then `ATZ` and up to 300 s for `Upload data successfully`. A firmware other than `v1.2.5` is noted; the run goes on. The port stays open for the next sensor.
- **Protocol:** one line per sensor, also for failed runs, encrypted on the phone (it holds the PINs). *CSV exportieren* writes `;`-separated UTF-8 with BOM: `datum;imei;iccid;pin;modell;version;konfig_ok;upload_ok;bemerkung`.
- **Code:** `core/.../dragino/` (flow, CSV), `shared/.../dragino/` (USB session, protocol), `shared/.../ui/dragino/`. Keep the commands in step with the constants at the top of the HTML file.
- **Status:** tested against a simulated sensor only, not yet on real hardware.
