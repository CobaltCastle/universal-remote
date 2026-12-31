# Backup format

Exports are UTF-8 JSON files written to a location the user chooses with the
Android file picker. The format is portable and versioned.

```json
{
  "format": "universal-remote-backup",
  "formatVersion": 2,
  "createdAtEpochMillis": 1766145600000,
  "appVersion": "0.1.0",
  "devices": [
    {
      "id": "0b9c…", "name": "Living room", "categoryId": "streaming",
      "manufacturerId": "roku", "modelId": "roku-player", "familyId": null, "modelNumber": null,
      "favorite": true,
      "connections": [
        { "id": "5e1f…", "protocolId": "roku-ecp", "host": "192.168.1.20", "port": 8060, "useTls": false,
          "commandSetId": null, "irProfileId": null, "confirmedAtEpochMillis": 1766145500000,
          "descriptionLocation": null, "discoveredName": null, "discoveredModel": null }
      ],
      "preferredConnectionId": "5e1f…",
      "identifiers": [ { "kind": "SERIAL_NUMBER", "value": "x00000000001" } ],
      "commands": [ { "id": "…", "label": "Netflix", "payload": "Lit_n", "protocolId": "roku-ecp" } ]
    }
  ],
  "remotes": [
    { "id": "…", "name": "Movie night", "deviceId": null, "columns": 3, "favorite": false,
      "buttons": [ { "id": "…", "position": 0, "label": "Home", "deviceId": "0b9c…", "commandPayload": "Home",
                     "x": 96.0, "y": 48.0, "shape": "circle", "rotation": 0, "color": "blue", "groupId": null, "commandName": "Home" } ] }
  ],
  "activities": [
    { "id": "…", "name": "Watch TV", "favorite": true,
      "steps": [ { "id": "…", "position": 0, "deviceId": "0b9c…", "label": "Home", "commandPayload": "Home", "delayMillis": 500 } ] }
  ],
  "preferences": { "theme_mode": "SYSTEM", "haptic_feedback": "true", "discover_on_open": "false" },
  "encryptedCredentials": null
}
```

## Versioning

- `format` must be `universal-remote-backup`.
- `formatVersion` is an integer. The app imports any version from 1 up to the
  version it knows (`BackupCodec.CURRENT_FORMAT_VERSION`) and migrates older
  structures step by step in `BackupCodec.migrate`. A file from a newer app
  version is refused with a clear message instead of being half-imported.
- Version 1 had one connection per device, written into the device itself
  (`protocolId`, `host`, `port`, `useTls`). It becomes a connection with the
  device's id, so credentials in an old backup still fit.
- Unknown fields are ignored, so adding optional fields does not need a new version.

## Remote buttons

`x` and `y` are the center of a button on a canvas that is 360 units wide, on every phone.
Without them, as in backups from before buttons could be moved freely, the app arranges
the buttons in rows of `columns`. `shape` is one of `pill`, `rectangle`, `square`, `circle`, `oval`,
`triangle`, `diamond`, `hexagon`, `arc` and `text`, and `color` one of `default`, `red`, `orange`, `yellow`,
`green`, `blue`, `cyan`, `purple` and `light-grey`; anything else becomes the default. `rotation` is clockwise in
steps of 45°. Buttons with the same `groupId` are moved together. The caption of a group has
an empty `commandPayload`. The size is not stored, because it follows from the text.

## Credentials

Credentials are **never** written in plaintext. By default they are left out.
If the user turns on "Include saved credentials" and sets a password (minimum
8 characters), `encryptedCredentials` holds:

```json
{
  "kdf": "PBKDF2WithHmacSHA256", "iterations": 600000, "salt": "<base64, 16 bytes>",
  "cipher": "AES/GCM/NoPadding", "iv": "<base64, 12 bytes>", "ciphertext": "<base64>"
}
```

The plaintext is `{"credentials": {"<connectionId>": "<secret>"}}`, encrypted with
a 256-bit key derived from the password, with fixed associated data
`universal-remote-credentials-v1`. A wrong password is detected by the GCM tag.
The password is never stored.

## Identifiers

`identifiers` holds serial numbers, MAC addresses and similar values by which a
device is recognised when its address changes. They are not secrets, but they do
identify your devices, so keep that in mind before you share a backup. `kind` is one of
`MANUFACTURER_ID`, `SERIAL_NUMBER`, `UPNP_UDN`, `MAC` and `HOSTNAME`.

## Bluetooth devices

For `bluetooth-hid` connections, `host` is the TV's Bluetooth address, or `null` if
it was never paired. Pairing keys stay in Android and are not exported, so pair
again after importing on another phone.

## Import behaviour

Import merges: items are matched by `id` and updated in place; nothing that is
missing from the file is deleted. References to devices that do not exist
after the import are set to `null`. If the file contains encrypted credentials
and no password is given, everything else is imported and the credentials are
skipped.
