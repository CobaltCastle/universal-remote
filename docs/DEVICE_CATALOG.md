# Device catalog

`app/src/main/assets/catalog/catalog.json` is the bundled, offline database of
protocols, categories, manufacturers, models and command sets. It ships inside
the APK and is loaded into Room on first launch (and again when an update ships
a higher `catalogVersion`). It is never downloaded.

## Structure

```jsonc
{
  "schemaVersion": 1,          // structure version understood by CatalogParser
  "catalogVersion": 3,         // bump on every content change so installed apps reload it
  "protocols": [ { "id", "name", "transport", "defaultPort", "discovery": [{"method": "SSDP|MDNS", "value", "manufacturer"?}],
                   "requiresCredentials", "allowsCustomCommands", "description" } ],
  "categories": [ { "id", "name" } ],
  "manufacturers": [ { "id", "name", "models": [ { "id", "name", "categoryId", "protocolIds": [],
                       "commandSetId", "capabilities": [], "notes" } ] } ],
  "commandSets": [ { "id", "protocolId", "commands": [ { "id", "label", "payload", "group" } ] } ]
}
```

A discovery hint's optional `manufacturer` is for services many brands share: the
hint then only applies if the device's own description names that manufacturer.
`requiresCredentials` means the TV must be paired before it accepts commands.

`CatalogParser` validates ids are unique and every reference resolves, and
`CatalogTest` fails the build if the bundled file is invalid or names a
protocol that has no implementation, or contains a command its protocol rejects.

## Adding a manufacturer or model

1. Add the manufacturer and model, pointing at an existing protocol and,
   if possible, an existing command set.
2. Bump `catalogVersion`.
3. Run `./gradlew :protocols:test`.
4. Cite your source for the commands in the pull request. Only use
   information you are allowed to redistribute under the project's non-commercial license
   (public protocol documentation, your own measurements). Never copy
   proprietary code databases.

## Adding a protocol

Protocols are code; see CONTRIBUTING.md. The catalog may only reference
protocols listed in `Protocols.IMPLEMENTED`.

## Current contents

| Protocol | Devices |
| --- | --- |
| `roku-ecp` (Roku External Control Protocol, HTTP 8060, SSDP `roku:ecp`) | Roku players and sticks; Roku TVs from TCL, Hisense, Sharp and others |
| `samsung-tizen` (WebSocket 8002/8001, SSDP) | Samsung smart TVs from 2016 on |
| `lg-webos` (WebSocket 3001/3000, SSDP) | LG webOS TVs from 2014 on |
| `sony-bravia` (HTTP 80, SSDP) | Sony BRAVIA TVs with IP control |
| `vizio-smartcast` (HTTPS 7345/9000, mDNS `_viziocast._tcp`) | Vizio SmartCast TVs from 2016 on |
| `android-tv` (TLS 6466, pairing 6467, mDNS `_androidtvremote2._tcp`) | Android TV and Google TV: Chromecast with Google TV, Sony, TCL, Hisense, Philips and others |
| `hisense-vidaa` (MQTT 36669, mDNS/SSDP) | Hisense VIDAA TVs that accept local apps, mostly before 2022 |
| `bluetooth-hid` (this phone as a Bluetooth HID remote) | Fire TV, and TVs and boxes that accept Bluetooth remotes or keyboards |
| `generic-http` (user-defined `METHOD /path` commands, mDNS `_http._tcp`) | Any device with a simple local HTTP API |
| `demo` (no I/O) | Demo TV |

Payload formats:

| Protocol | Command |
| --- | --- |
| `samsung-tizen` | A key such as `KEY_VOLUP`; `power:on` |
| `lg-webos` | `button:NAME`, or `ssap://...` optionally followed by a JSON object; `power:on` |
| `sony-bravia` | A Base64 IRCC code; `power:on` |
| `vizio-smartcast` | `CODESET,CODE`; `input:NAME` |
| `android-tv` | An Android key name such as `KEYCODE_HOME`, or its number |
| `hisense-vidaa` | A key such as `KEY_HOME`; `source:NAME` |
| `bluetooth-hid` | A key such as `VOLUME_UP` (see `HidKey`), or a USB HID usage as `consumer:0xE9` or `key:0x28` |

## User customisation

Users can add their own devices (manual address), add custom commands to any
device, build custom remote layouts from any device's commands, and export or
import all of it as JSON (see BACKUP_FORMAT.md).
