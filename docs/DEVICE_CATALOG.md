# Device catalog

`app/src/main/assets/catalog/catalog.json` is the bundled, offline database of
protocols, categories, manufacturers, models and command sets. It ships inside
the APK and is loaded into Room on first launch (and again when an update ships
a higher `catalogVersion`). It is never downloaded.

## Updating without an app update

**Settings > Device database** imports a newer catalog file that the user picks. It goes
through the same validation as the bundled file, and is refused if its
`schemaVersion` differs or its `catalogVersion` is not higher. A file may only use
protocols this version of the app has. An app update with a higher
`catalogVersion` replaces an imported file.

## Structure

```jsonc
{
  "schemaVersion": 2,          // structure version understood by CatalogParser
  "catalogVersion": 4,         // bump on every content change so installed apps reload it
  "protocols": [ { "id", "name", "transport", "defaultPort", "discovery": [{"method": "SSDP|MDNS", "value", "manufacturer"?}],
                   "requiresCredentials", "stateFeedback", "powerControl", "wakeFromSleep",
                   "allowsCustomCommands", "description" } ],
  "categories": [ { "id", "name" } ],
  "manufacturers": [ { "id", "name", "models": [ { "id", "name", "categoryId", "protocolIds": [],
                       "commandSetId", "capabilities": [], "notes" } ] } ],
  "commandSets": [ { "id", "protocolId", "commands": [ { "id", "label", "payload", "group" } ] } ],

  // Television database used by the guided setup
  "networkDrivers": [ { "protocolId", "controlPorts": [{"port", "tls", "purpose"}], "otherPorts": [],
                        "authentication": "NONE|APPROVE_ON_TV|PIN_FROM_TV|KEY_FROM_TV_SETTINGS", "instructions" } ],
  "modelFamilies": [ { "id", "manufacturerId", "name", "platform", "yearFrom", "yearTo", "modelPatterns": [] } ],
  "televisionModels": [ { "modelNumber", "manufacturerId", "familyId" } ],
  "compatibility": [ { "manufacturerId", "familyId"?, "protocolId", "commandSetId",
                       "support": "KNOWN|LIKELY|POSSIBLE", "notes" } ],
  "irProfiles": [ { "id", "name", "encoding", "carrierHz", "commandSetId", "source",
                    "appliesTo": [{"manufacturerId", "familyIds"?, "verification": "DOCUMENTED|COMMUNITY|UNVERIFIED"}] } ]
}
```

The entities refer to each other by id only. A family groups the TVs of one maker
that share a platform. `compatibility` without a `familyId` applies to the maker as
a whole and is what the user gets with an unknown model.

`modelPatterns` are regular expressions matched from the start of the model
number, ignoring case, spaces and dashes. A listed `televisionModels` entry wins
over a pattern. Patterns of one maker must not overlap.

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

For a television, also add its family (or a pattern to an existing one) and a
`compatibility` entry. Use `KNOWN` only if a maker's document or an established
project says so, `LIKELY` for a family that mostly works, and `POSSIBLE` otherwise.

## Adding infrared codes

1. Add a command set for the protocol `infrared`, and an `irProfiles` entry with its `source`.
2. Set `verification` honestly: `DOCUMENTED` for the maker's own document, `COMMUNITY`
   for codes read from a working remote, `UNVERIFIED` for a guess from a related TV.
3. Include a command with the id `vol-up`, `mute` or `input`, or the profile cannot be tested during setup.
4. Record the source and its license in THIRD_PARTY_LICENSES.md.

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
| `infrared` (the phone's transmitter) | TVs of the makers listed under `irProfiles` |
| `generic-http` (user-defined `METHOD /path` commands, mDNS `_http._tcp`) | Any device with a simple local HTTP API |
| `demo` (no I/O) | Demo TV |

Payload formats:

| Protocol | Command |
| --- | --- |
| `samsung-tizen` | A key such as `KEY_VOLUP`; `power:on` |
| `lg-webos` | `button:NAME`, or `ssap://...` optionally followed by a JSON object; `power:on`; `power:toggle` |
| `sony-bravia` | A Base64 IRCC code; `power:on`; `power:toggle` |
| `vizio-smartcast` | `CODESET,CODE`; `input:NAME` |
| `android-tv` | An Android key name such as `KEYCODE_HOME`, or its number |
| `hisense-vidaa` | A key such as `KEY_HOME`; `source:NAME` |
| `bluetooth-hid` | A key such as `VOLUME_UP` (see `HidKey`), or a USB HID usage as `consumer:0xE9` or `key:0x28` |
| `infrared` | See below |

Infrared payloads. Numbers are hexadecimal unless noted:

| Payload | Meaning |
| --- | --- |
| `nec:04FB:02` | NEC: the two address bytes in the order they are sent, then the command. A two-digit command is followed by its inverse; four digits are sent as they are |
| `samsung:0707:07` | Samsung32 |
| `sony12:`, `sony15:`, `sony20:` | Sony SIRC with 12, 15 or 20 bits |
| `rc5:`, `rc6:` | Philips RC-5 and RC-6 mode 0 |
| `sharp:21:14` | Sharp. `20` in the address is the extension bit |
| `panasonic:80:00:20` | Panasonic: device, subdevice, function |
| `rca:F:2F@38000` | RCA. `@` gives a carrier other than the usual one, in decimal hertz |
| `raw:38000:9000,4500,…` | Carrier in hertz, then on and off times in microseconds, in decimal |

## User customisation

Users can add their own devices (manual address), add custom commands to any
device, build custom remote layouts from any device's commands, and export or
import all of it as JSON (see [BACKUP_FORMAT.md](BACKUP_FORMAT.md)).
