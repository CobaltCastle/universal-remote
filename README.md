# Universal Remote

A universal remote application for Android. No ads, bloatware, spyware, or credit card required. Just a free universal remote application.

**[⬇ Download the latest APK](https://github.com/Rakiir/universal-remote/releases/latest/download/universal-remote.apk)** · [All releases](https://github.com/Rakiir/universal-remote/releases/latest) · [Checksums](https://github.com/Rakiir/universal-remote/releases/latest/download/SHA256SUMS)

Universal Remote is free of charge for personal, non-commercial use, and its source code is public ([Personal Use, Non-Commercial License](LICENSE)). You install it, it works. There is nothing to sign up for and nothing to connect to except the devices in your home.

- **No account**, no registration, no API keys, no personal information.
- **No ads, no tracking, no analytics, no telemetry**, no crash reporting that leaves the phone.
- **No cloud.** All data lives in an on-device database. There is no backend server.
- **No internet required.** The app only talks directly to devices on your local network or paired over Bluetooth, and refuses any internet address in code, not just in a policy.
- **No Google Play Services.** Works on de-Googled phones and installs from GitHub Releases.
- **You own your data.** Export everything to a JSON file you choose, import it anywhere.

Privacy is enforced by the architecture and checked automatically on every build; see [Privacy verification](#privacy-verification).

## What it does today

| Feature | Details |
| --- | --- |
| Supported devices | Samsung, LG, Sony, Vizio, Roku, Android TV / Google TV and Hisense VIDAA TVs over Wi-Fi (see [Supported TVs](#supported-tvs)); Fire TV and other TVs and boxes that accept a [Bluetooth remote](#bluetooth); any device with a simple local HTTP API (your own commands); a built-in Demo TV that needs no network |
| Discovery | SSDP/UPnP and mDNS/DNS-SD on your Wi-Fi only, while the Find devices screen is open |
| Manual setup | Add any device by IP address or local host name (`*.local`, `*.lan`, `*.home.arpa`) |
| Custom remotes | Build button grids mixing commands from several devices |
| Activities | Run a sequence of commands with delays, e.g. "TV on, amp on, HDMI 1" |
| Favorites | Star devices, remotes and activities to keep them on top |
| Backup | Versioned JSON export/import via the system file picker; credentials only if you opt in, encrypted with your password |

## Supported TVs

Everything goes straight from the phone to the TV. You pair once, and no brand account or cloud service is involved.

| TV | Works with | First-time setup |
| --- | --- | --- |
| Samsung | Smart TVs from 2016 on | Choose *Allow* on the TV |
| LG | webOS TVs from 2014 on | Accept the request on the TV |
| Sony | BRAVIA smart TVs with IP control | On the TV, under **Settings > Network > Home network > IP control**, set *Authentication* to *Normal and Pre-Shared Key* and choose a key, then enter it in the app. Menu names vary by model. A Sony with Android TV or Google TV can be added as Android TV instead |
| Vizio | SmartCast TVs from 2016 on | Enter the PIN shown on the TV |
| Android TV / Google TV | Chromecast with Google TV and TVs from Sony, TCL, Hisense, Philips and others | Enter the code shown on the TV |
| Hisense VIDAA | Models that accept local apps, mostly before 2022 | Enter the PIN shown on the TV |
| Roku | Players and Roku TVs | **Settings > System > Advanced system settings > Control by mobile apps > Network access**: *Default* or *Permissive* |

Known limits:

- These connections are tested against simulated TVs. Reports from real models are welcome.
- Samsung's 2014 and 2015 models use a different encrypted protocol and are not supported.
- Newer Hisense VIDAA firmware only accepts Hisense's own app, and this project does not ship keys taken from it.
- Turning a TV on over Wi-Fi depends on the model and its "turn on with mobile" or "quick start" setting. Android TV and VIDAA can only be toggled while they are still on the network.

### Bluetooth

The phone can also act as an ordinary Bluetooth remote. This needs no Wi-Fi and nothing installed on the TV, and works with devices that accept Bluetooth remotes or keyboards, such as Fire TV, Android TV and Google TV.

1. Choose **+ Add device**, then *Fire TV (Bluetooth)* or *Any TV or box that accepts Bluetooth remotes or keyboards*, and save.
2. Tap **Make visible for 2 minutes**. On the TV, open its Bluetooth or "Remotes & accessories" settings and add your phone.
3. Choose the TV in the app.

Known limits:

- The phone needs Android 9 or newer, and a few manufacturers turn this feature off. The app tells you if so.
- The TV decides which buttons it reacts to. TVs that only accept their own maker's Bluetooth remote will not pair.
- Most devices cannot be turned on this way, because their Bluetooth is off in standby.
- Android only allows this while the app is on the screen, and with one TV at a time. The first button press after opening the app takes a moment to connect.
- It has not been tried with many real TVs yet. Reports are welcome.

Infrared is not implemented yet; the permission for it is deliberately not requested until it is.

## Permissions

The app requests the minimum. The release build fails if the merged manifest gains any permission that is not listed here (`scripts/privacy_policy.json`).

| Permission | Why it exists | When it is used |
| --- | --- | --- |
| `android.permission.INTERNET` | Android requires it for **any** socket, including connections to a TV on your own Wi-Fi. It is used exclusively for direct local-device communication: `LocalNetworkPolicy` rejects every destination that is not a private, link-local or loopback address before a socket is opened, redirects are never followed, and host names are only resolved if they are local names. | When you press a button, run an activity, or open Find devices |
| `android.permission.ACCESS_NETWORK_STATE` | Lets the Find devices screen tell you that you are not on Wi-Fi or Ethernet, instead of silently finding nothing. | Only when Find devices is opened |
| `android.permission.BLUETOOTH_CONNECT` | Android 12 and newer: connect to the TV you paired and send it button presses. Android shows this as "Nearby devices". | Asked for only when you pair a Bluetooth device; used while you pair or control one |
| `android.permission.BLUETOOTH_ADVERTISE` | Android 12 and newer: let the TV find this phone during pairing. Also part of "Nearby devices". | Only when you tap *Make visible*, for 2 minutes |
| `android.permission.BLUETOOTH`, `android.permission.BLUETOOTH_ADMIN` | The older equivalents, which Android 9 to 11 demand from an app that acts as a Bluetooth remote. Limited to those versions with `maxSdkVersion="30"`. | Same as above |
| `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Not a user permission. AndroidX Core declares it for the app's own internal broadcast receivers so other apps cannot send them broadcasts. It grants nothing. | Internal |

Permissions the app explicitly **does not** have, and actively strips if a library tries to add them: advertising ID (`AD_ID`, Ad Services), Bluetooth scanning (`BLUETOOTH_SCAN`; the TV looks for the phone, never the other way round), location, phone state, wake lock, boot receiver, foreground service. No storage permission is needed either, because backups use the Storage Access Framework.

Planned, only when the matching feature ships: `TRANSMIT_IR` (phones with an IR blaster), and `NEARBY_WIFI_DEVICES`/local-network access if a future Android version requires it for local discovery.

## Install

> Early releases are signed with a public **test key** while the real release key is being set up. They install and update normally, but when the project switches to its real key you will need to uninstall the app once (export your configuration in Settings first, then import it again). See [docs/BUILDING.md](docs/BUILDING.md#github-releases).

1. Download [universal-remote.apk](https://github.com/Rakiir/universal-remote/releases/latest/download/universal-remote.apk) from the latest release.
2. Optionally verify it: `sha256sum universal-remote.apk` and compare with `SHA256SUMS` in the same release.
3. Open it on your phone and allow installing from your browser or file manager when Android asks.

Android 8.0 (API 26) or newer. Google Play Services are not needed.

To set up your TV, see [Supported TVs](#supported-tvs).

## Build from source

Requirements: JDK 17 and the Android SDK (platform 36). Everything else is fetched by the Gradle wrapper, whose distribution checksum is pinned.

```sh
git clone https://github.com/Rakiir/universal-remote.git
cd universal-remote
./gradlew :core:test :protocols:test  # pure-Kotlin tests, no Android SDK needed
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease  # app/build/outputs/apk/release/app-release-unsigned.apk
```

Signed release APKs, dependency locking and updating dependencies are covered in [docs/BUILDING.md](docs/BUILDING.md).

## Reproducible builds

Release APKs are built so that anyone can rebuild them from the tagged source and get the same bytes:

- Gradle wrapper pinned by version **and** SHA-256 (`gradle/wrapper/gradle-wrapper.properties`); the wrapper JAR is validated in CI.
- Every dependency version is pinned in `gradle/libs.versions.toml` and every resolved configuration is locked in `gradle.lockfile` files. CI fails if a lockfile is stale.
- Only Maven Central and Google's Maven repository are allowed (`settings.gradle.kts`).
- Archives are built without file timestamps and with a stable file order.
- No VCS info and no Google-encrypted dependency metadata are embedded in the APK (`vcsInfo.include = false`, `dependenciesInfo { includeInApk = false }`).
- Builds use a fixed JDK (Temurin 17) and the build cache is disabled for releases.
- CI builds the release APK twice from two different directories and fails if the two files differ.

To verify a published release yourself:

```sh
git checkout v0.3.0                                   # the release tag
./gradlew --no-build-cache -PappVersion=0.3.0 clean :app:assembleRelease  # with JDK 17; version = tag without "v"
# Compare everything except the signature with the published APK:
pip install apksigcopier
apksigcopier compare --unsigned universal-remote.apk app/build/outputs/apk/release/app-release-unsigned.apk && echo "Reproduced"
```

Each release also publishes `universal-remote-unsigned.apk`, which should be byte-identical to your local `app-release-unsigned.apk` (`sha256sum` both). Details and troubleshooting: [docs/BUILDING.md#reproducible-builds](docs/BUILDING.md#reproducible-builds).

## Privacy verification

Every push and pull request runs a **verification stage** in [CI](.github/workflows/ci.yml):

| Check | What it proves |
| --- | --- |
| Dependency audit | Lockfiles are current; shipped dependencies are scanned for known vulnerabilities (OSV); every runtime dependency group has been reviewed |
| Privacy release checklist | `scripts/verify_privacy.py` confirms no tracking, advertising, analytics, crash-reporting, cloud or Play Services library is in the dependency tree; only allow-listed permissions are in the merged manifest; no hard-coded internet URLs exist in the sources; no secret is logged; cloud backup is off. The checklist is attached to each run and to every GitHub Release |
| Offline device tests | Instrumented tests run on an emulator **without Google Play Services** and with Wi-Fi and mobile data switched off: create devices, remotes and activities, restart, verify persistence, export and import |
| Reproducible build | Two independent release builds must be byte-identical |

Run the privacy checks locally with `python3 scripts/verify_privacy.py`.

## Project layout

| Path | Contents |
| --- | --- |
| `models/` | `Device`, `RemoteCommand`, `DeviceCapabilities` and the catalog model |
| `core/` | `DeviceManager`, `DeviceDiscovery`, `CommandManager`, `RemoteDevice`, plus local networking, backup format and logging |
| `protocols/` | One folder per protocol: `androidtv`, `roku`, `webos`, `samsung`, `smartcast`, `bravia`, `vidaa`, `bluetooth`, `generic` |
| `app/` | Android app: storage, Keystore credential store, mDNS, Bluetooth, and `ui/` with `DeviceSelection`, `RemoteControl` and `Settings` |
| `app/src/main/assets/catalog/catalog.json` | Bundled manufacturer, model, protocol and command definitions |
| `scripts/` | Privacy verification and its policy file |
| `docs/` | [Architecture](docs/ARCHITECTURE.md), [building and releasing](docs/BUILDING.md), [backup format](docs/BACKUP_FORMAT.md), [device catalog](docs/DEVICE_CATALOG.md), [release checklist](docs/RELEASE_CHECKLIST.md) |

## Contributing, security and license

- [CONTRIBUTING.md](CONTRIBUTING.md): how to add devices and protocols, and the privacy rules every change must follow.
- [SECURITY.md](SECURITY.md): how to report a vulnerability privately.
- [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)
- [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)

Universal Remote is licensed under the [Personal Use, Non-Commercial License](LICENSE). You may use, change and share it, including modified versions, for personal, non-commercial purposes and free of charge. Selling it, monetizing it or using it in a business needs written permission from the copyright holder. The license file has the full terms.
