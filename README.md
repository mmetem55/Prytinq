# Prytinq

[![License: GPL v2+](https://img.shields.io/badge/license-GPL--2.0--or--later-blue.svg)](LICENSE)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-green.svg)

Print and scan from an Android phone over USB, Wi-Fi or Bluetooth. No root, no helper app, no account.

Developer: **mmetem55**

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/screenshots/overview-dark.jpg">
    <img src="docs/assets/screenshots/overview.jpg" alt="Prytinq screenshots: home, print preview, Print Studio, connection tools, settings">
  </picture>
</p>

## Features

- Print documents (PDF, Word, text), photos and shared text: duplex, borderless, several pages per sheet, signature.
- Print Studio: QR codes, barcodes, photo sheets, collages and calendars.
- Scan to PDF/JPEG with margin trimming and offline text recognition (English, Turkish); save, share or send by e-mail.
- Android print service: every app's Print menu can use the printer.
- Ink levels, page-left estimate and low-ink notifications; head cleaning and alignment wizard.
- Connection tools: Wi-Fi Direct, join the printer's own network, home-network setup guide for any maker, printer details, diagnostics, QR / NFC pairing.
- Resizable home-screen widgets, launcher shortcuts, Quick Settings tiles.
- Built-in drivers: HPLIP (hpcups, hpps), Epson ESC/P-R, Gutenprint (Canon, Epson, Lexmark, PCL and more), IPP / AirPrint / Mopria.
- 17 languages with an in-app language switch; light, dark and dynamic themes.

## Requirements

- Android 8.0 (API 26) or newer; built for API 36.
- arm64-v8a, armeabi-v7a or x86_64 (one APK per family, plus a universal APK).
- A printer from the in-app list: Settings → Printers → Supported printers.

## Build

```
export JAVA_HOME=<JDK 17+>
./gradlew assembleRelease  # SDK 36, NDK 26.2, CMake 3.22.1
./gradlew testDebugUnitTest
```

See [docs/BUILDING.md](docs/BUILDING.md) for signing and per-ABI outputs.

## Documentation

| File | Contents |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Package map, print and scan flow, native libraries |
| [docs/BUILDING.md](docs/BUILDING.md) | Toolchain, signing, tests, release outputs |
| [docs/FDROID.md](docs/FDROID.md) | F-Droid inclusion checklist and draft build recipe |
| [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md) | Bundled code, licenses and local changes |
| [docs/privacy-policy.md](docs/privacy-policy.md) | Privacy policy |
| [CONTRIBUTING.md](CONTRIBUTING.md) | How to work on the code |

## License

GNU General Public License, version 2 or (at your option) any later version; see [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md).
The program comes with no warranty. Printer brand names belong to their owners.
