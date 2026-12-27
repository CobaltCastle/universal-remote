# Security policy

## Reporting a vulnerability

Please report security problems privately through GitHub:
**[Report a vulnerability](https://github.com/Rakiir/universal-remote/security/advisories/new)**.
Do not open a public issue for a vulnerability.

Include the app version, Android version, what an attacker can do, and steps to
reproduce. You should get a reply within 7 days. Fixes are released as soon as
practical and credited in the release notes unless you prefer otherwise.

## Supported versions

Only the latest release receives security fixes.

## What is in scope

Especially interesting:

- Any way to make the app contact a host outside the local network
  (bypassing `LocalNetworkPolicy`, redirects, DNS rebinding, SSDP `LOCATION`
  tricks, crafted backups or catalog entries).
- Exposure of stored device credentials (Keystore-encrypted database entries,
  password-protected backups, logs, diagnostics export).
- Malicious backup files that crash the app, corrupt data or execute code.
- Any data leaving the device without an explicit user action.

## Security design

- All persistent data stays on the device; Android cloud backup and device
  transfer are disabled.
- Device credentials are encrypted with a non-exportable AES-256-GCM key in the
  Android Keystore.
- Backups exclude credentials by default. When included, they are encrypted
  with PBKDF2-HMAC-SHA256 (600,000 iterations) and AES-256-GCM using a
  user-chosen password.
- Network access is limited in code to loopback, private, link-local and
  unique-local addresses; host names are only resolved if they are local names
  and every resolved address must be local; HTTP redirects are not followed.
- As a Bluetooth remote the app only sends key presses, to the one paired TV the user
  chose. It is active only while the app is on the screen, and never scans.
- Only system certificate authorities are trusted, with one exception: TVs use
  self-signed certificates, so the app remembers a TV's public key when you
  pair it and refuses any other key for that TV afterwards. The first
  connection has nothing to compare with, so pair on a network you trust.
- Sony TVs, and older models of some other brands, only offer an unencrypted
  local connection. Others on the same Wi-Fi could read their pairing secret;
  do not reuse a password as the Sony pre-shared key.
- Logs are redacted and kept in memory; they are written only to a file the
  user selects.
