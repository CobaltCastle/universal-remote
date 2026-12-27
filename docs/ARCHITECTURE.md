# Architecture: offline-first, privacy-first

Universal Remote is a self-contained Android app. After installation it needs
no account, server, database service, API key or internet connection. Privacy
is a property of the code, not of a policy document.

## Principles

1. Free of charge for personal, non-commercial use, with public source code (Personal Use, Non-Commercial License).
2. Zero advertisements, tracking, telemetry and analytics.
3. Zero account requirements and no cloud dependencies.
4. No mandatory internet connectivity: network access is limited to the user's local network.
5. No unnecessary permissions, background services or bundled extras.

## Modules

```
models/     Pure Kotlin/JVM data: Device, RemoteCommand, DeviceCapabilities,
            DiscoveredDevice, and the catalog model with its validating parser
core/       Pure Kotlin/JVM. No Android dependency, testable anywhere.
            DeviceManager     add, validate, pair and delete devices
            DeviceDiscovery   SSDP and mDNS search matched against the catalog
            CommandManager    sends commands and runs activities
            RemoteDevice      the interface every protocol implements
            net/        LocalNetworkPolicy, HTTP, TLS and WebSocket clients, Wake-on-LAN
            discovery/  SSDP request/response handling, UPnP description parsing
            backup/     Versioned backup format, PBKDF2 + AES-GCM password encryption
            log/        Secret redaction
protocols/  Pure Kotlin/JVM. One folder per protocol: androidtv, bluetooth, bravia,
            generic, roku, samsung, smartcast, vidaa, webos. ProtocolRegistry creates
            devices, TvPairing pairs them.
app/        Android application
            data/       Room database, DAOs, DataStore preferences, catalog seeding
            security/   Android Keystore credential store
            discovery/  NsdManager (mDNS) on the device
            bluetooth/  acts as a Bluetooth remote through Android's HID device profile
            backup/     Export/import through the Storage Access Framework
            ui/         Compose screens: DeviceSelection, RemoteControl, Settings, ...
```

Modules depend on each other in one direction: `models` <- `core` <-
`protocols` <- `app`. `core` never names a brand; it receives the protocols as
a `RemoteDeviceFactory`. The screens stay in `app` because Compose needs Android.

Device **definitions** (`app/src/main/assets/catalog/catalog.json`) are data;
**protocols** (`protocols/`) are code. Adding a model is a JSON change.

## Storage (all on the device)

| What | Where |
| --- | --- |
| Devices, connection settings, manufacturer/model, cached discovery metadata | Room table `devices` |
| User-defined commands | `device_commands` |
| Custom remote layouts and buttons | `remote_layouts`, `remote_buttons` |
| Activities (macros) and their steps | `activities`, `activity_steps` |
| Favorites | `favorite` column on devices, remotes and activities |
| Device credentials | `credentials`, AES-256-GCM ciphertext; the key is a non-exportable Android Keystore key |
| Bundled manufacturer, model, protocol and command metadata | `catalog_*` tables, loaded from the APK's `catalog.json` |
| Preferences (theme, haptics, catalog version) | Jetpack DataStore |

The database is created automatically on first launch by Room, and the
catalog is loaded from the APK on first launch and after any app update that
ships a newer `catalogVersion`. No setup is required. On first launch a
network-free **Demo TV** is added so the app is usable immediately.

### Deletion and update rules

- Deleting a device cascades only to what it owns: its custom commands and
  its credential. Remote buttons, remote layouts and activity steps that
  reference it are kept, with the reference set to `NULL`; the UI shows them as
  "device missing".
- All writes use `@Upsert` (update in place). `REPLACE` is never used because
  it deletes and re-inserts rows, which would fire `ON DELETE` actions.
- Catalog tables have no foreign keys from user tables, so replacing the
  catalog on update can never remove user configuration.

These rules are covered by `OfflinePersistenceTest`.

## Network

Allowed:

- SSDP M-SEARCH to `239.255.255.250:1900` and the unicast replies.
- mDNS/DNS-SD through Android's `NsdManager`.
- HTTP, WebSocket, MQTT and Android TV remote connections, with TLS where the
  device offers it, to configured devices on the local network.
- A Wake-on-LAN broadcast on the local network when the user turns on a paired TV.

Enforced in code by `LocalNetworkPolicy`:

- Destinations must be loopback, RFC 1918 private, link-local, IPv6
  unique-local, or local-scope multicast. Public addresses, CGNAT
  (`100.64.0.0/10`) and the unspecified address are refused.
- Host names are only resolved if they are local names (`*.local`, `*.lan`,
  `*.home.arpa`, `*.internal`, single-label names). Every address a name
  resolves to must be local (DNS-rebinding defence), and the connection is
  made to the validated IP, not the name.
- `LocalHttpClient` never follows redirects, disables caches and rechecks the
  policy for every request. Generic HTTP commands may only contain a path,
  never a full URL.
- SSDP replies are ignored unless the sender is local and the `LOCATION` URL
  points back at the sender.

There is no background networking: discovery runs only while the Find
devices screen is open, and commands are sent only when the user presses a
button or runs an activity. There are no update checks, remote configs or
downloads of device definitions.

The network security config allows cleartext because many home devices (for
example Roku ECP) only speak HTTP; locality is enforced by the policy above.
Only system CAs are trusted, except for paired TVs, which use self-signed
certificates: `PinnedTrust` stores the TV's public key when it is paired and
refuses every other key before any credential is sent. The pin and the pairing
secret are stored together in the encrypted credential.

Connections that a TV needs open are closed after 20 seconds without a command.

## Bluetooth

The phone presents itself as a standard HID keyboard with media keys
(`HidDescriptor`), through Android's public `BluetoothHidDevice` API (Android 9
and newer). `protocols/bluetooth` turns a command into key reports and is tested
without a radio; `app/bluetooth` implements its `BluetoothLink`.

- The app never scans. The TV searches for the phone, which is visible only
  after the user confirms Android's own dialog, for two minutes.
- Pairing keys are kept by Android, not by the app. The app stores only the
  TV's Bluetooth address, in the device's `host` field. It is part of a backup,
  but another phone has to be paired again.
- The registration ends when the app leaves the screen (`MainActivity.onStop`;
  Android enforces it too), so the phone is never a remote in the background.
- Bluetooth addresses are not logged.

## Privacy controls

- `android:allowBackup="false"` and `data_extraction_rules.xml` disable
  Android cloud backup and device-to-device transfer.
- Diagnostics (`AppLog`) are redacted, kept in memory and only written to a
  file the user picks. Logcat output exists only in debug builds; release
  builds also strip `Log.v`/`Log.d` via R8.
- No advertising ID: the `AD_ID` and Ad Services permissions are removed from
  the merged manifest even if a library adds them.
- No Google Play Services or Google-only APIs. Dynamic color, Keystore,
  NsdManager, Storage Access Framework and SQLite are platform APIs.

## Backup and restore

See [BACKUP_FORMAT.md](BACKUP_FORMAT.md). Exports go through the Storage
Access Framework so the user chooses the location. Credentials are excluded
unless the user opts in and sets a password.

## Verification

See the README's "Privacy verification" section and
[RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md).

## Definition of done

The app is complete only when all of these hold; each one is checked by code
or CI where possible:

| Requirement | How it is met / checked |
| --- | --- |
| Installs and operates independently | No server code or configuration exists; offline emulator tests |
| No external database | Room + DataStore only |
| No account | No sign-in code or dependencies |
| No cloud service | Dependency deny-list; destination scan; `LocalNetworkPolicy` |
| No advertising | Dependency deny-list; AD_ID permission removed |
| No analytics or telemetry | Dependency deny-list; no network code outside `LocalHttpClient`/discovery |
| No unnecessary permissions | Permission allow-list on the merged manifest |
| All user data stored locally | Cloud backup disabled; export only via user action |
| Works without internet | Instrumented tests with Wi-Fi and data off |
| Talks directly to local devices | `LocalNetworkPolicy` unit tests |
| Export and import work | `BackupCodecTest`, `OfflinePersistenceTest.exportAndImportRoundTrip` |
| Works without Google Play Services | Emulator tests on an AOSP image without GMS |
| Dependencies and licenses documented | `THIRD_PARTY_LICENSES.md`; unreviewed runtime groups fail CI |
| Source and build instructions public | This repository; README; BUILDING.md |
