# Third-party licenses

Universal Remote is licensed under the [Personal Use, Non-Commercial License](LICENSE).
That license covers this project's own code. The libraries below are the only
ones it ships, and each stays under its own license. Every runtime
dependency must be listed here before it is added; `scripts/verify_privacy.py`
fails CI for runtime dependency groups that have not been reviewed
(`allowed_dependency_groups` in `scripts/privacy_policy.json`).

Exact versions are in `gradle/libs.versions.toml` and the `gradle.lockfile`
files. Each release also attaches `release-dependencies.txt`, the complete
resolved runtime dependency tree.

## Shipped in the APK

| Component | Maven group(s) | License | Purpose |
| --- | --- | --- | --- |
| Kotlin standard library | `org.jetbrains.kotlin` | Apache-2.0 | Language runtime |
| kotlinx.coroutines | `org.jetbrains.kotlinx` | Apache-2.0 | Background work |
| kotlinx.serialization | `org.jetbrains.kotlinx` | Apache-2.0 | Catalog and backup JSON |
| JetBrains annotations | `org.jetbrains:annotations` | Apache-2.0 | Nullability annotations (compile-time) |
| AndroidX Core, Activity, Lifecycle, SavedState | `androidx.*` | Apache-2.0 | Android app foundations |
| Jetpack Compose (UI, Foundation, Material 3, Runtime) | `androidx.compose.*` | Apache-2.0 | User interface |
| Room | `androidx.room`, `androidx.sqlite` | Apache-2.0 | Local database (uses Android's built-in SQLite, which is public domain) |
| DataStore | `androidx.datastore` | Apache-2.0 | Preferences (includes a shaded copy of Protocol Buffers lite, BSD-3-Clause) |
| Okio | `com.squareup.okio` | Apache-2.0 | File I/O used by DataStore; no network use |
| AndroidX support libraries pulled in by the above (annotation, arch core, collection, concurrent, emoji2, profile installer, startup, tracing, versioned parcelable, etc.) | `androidx.*` | Apache-2.0 | Transitive |
| Guava ListenableFuture | `com.google.guava:listenablefuture` | Apache-2.0 | Transitive (AndroidX); an empty marker artifact |
| JSpecify | `org.jspecify` | Apache-2.0 | Nullability annotations (transitive) |

None of these libraries contain analytics, advertising, tracking or network
code that contacts third parties. Google Play Services and Firebase are not
used and are blocked by the privacy checks.

## Build and test only (not shipped)

| Component | License |
| --- | --- |
| Gradle and Gradle wrapper | Apache-2.0 |
| Android Gradle Plugin, Android SDK build tools, lint | Apache-2.0 |
| Kotlin compiler, Compose compiler plugin, KSP | Apache-2.0 |
| JUnit 4 | EPL-1.0 |
| Hamcrest | BSD-3-Clause |
| AndroidX Test | Apache-2.0 |
| OSV-Scanner (CI) | Apache-2.0 |

## Data and documents

| Item | Source | License / basis |
| --- | --- | --- |
| Roku ECP key names in `catalog.json` | Roku's public External Control Protocol documentation | Interoperability identifiers (facts); no code or text copied |
| Samsung remote key names and connection messages | Observed behaviour described by the samsungtvws project (LGPL-3.0) | Interoperability identifiers (facts); no code copied |
| LG webOS registration manifest (including LG's public test signature), button names and `ssap://` addresses | aiowebostv (Apache-2.0) | Apache-2.0; reimplemented in Kotlin with the manifest values reused |
| Sony IRCC codes and REST methods | Sony's public BRAVIA Professional Displays documentation; pybravia (MIT) | Interoperability identifiers (facts); no code copied |
| Vizio SmartCast paths and key codes | pyvizio (GPL-3.0-only) and vizaio (MIT) | Interoperability identifiers (facts); no code copied |
| Android TV remote and pairing messages, Android key codes | Android Open Source Project (Apache-2.0) and public protocol descriptions | Interoperability identifiers (facts); no code copied |
| Hisense VIDAA topics and key names | Public Home Assistant community descriptions | Interoperability identifiers (facts); no code, certificates or keys copied |
| Infrared codes for Samsung, LG, Vizio, Sony, Philips (RC-6), Sharp and, as an unverified guess, Toshiba | [infrared-protocols](https://github.com/home-assistant-libs/infrared-protocols), Home Assistant Team | MIT, text below; the encoders are written for this project |
| Infrared codes for TCL (Android TV) and Panasonic | Tasmota's documentation of remote codes | Interoperability identifiers (facts); no text copied |
| Infrared codes for Roku TVs | Codes a TCL Roku TV owner (DDRBoxman) read from their remote and published | Interoperability identifiers (facts); no text copied |
| Infrared codes for Hisense | Hisense's public RS-232 and IR protocol document for commercial displays | Interoperability identifiers (facts); no text copied |
| Philips RC-5 codes | The published standard television command table | Interoperability identifiers (facts) |
| Device categories, manufacturer and model names | Written for this project | Personal Use, Non-Commercial License; trademarks belong to their owners and are used only to identify compatible devices |
| `CODE_OF_CONDUCT.md` | Contributor Covenant 2.1 | CC BY 4.0 |
| `LICENSE` | Written by the project owner | This project's own license |

No proprietary device databases, commercial IR code sets or copyrighted remote
definitions are included. IR codes are only added from sources whose license
permits redistribution or as individual published facts, with the source recorded here.

### infrared-protocols

```
MIT License

Copyright (c) 2026 Home Assistant Team

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
