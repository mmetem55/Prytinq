<p align="center">
  <img src="docs/assets/icon.png" width="192" height="192" alt="Prytinq logo">
</p>

<h1 align="center">Prytinq</h1>

<p align="center">
  Print and scan from an Android phone over USB, Wi-Fi or Bluetooth.<br>
  No root, no helper app, no account.
</p>

<p align="center">
  <a href="https://github.com/mmetem55/Prytinq/releases/latest">
    <img src="https://img.shields.io/github/v/release/mmetem55/Prytinq?label=release" alt="Latest release">
  </a>
  <a href="https://github.com/mmetem55/Prytinq/actions/workflows/ci.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/mmetem55/Prytinq/ci.yml?label=CI" alt="CI">
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/license-GPL--2.0--or--later-blue.svg" alt="License: GPL v2+">
  </a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/screenshots/overview-dark.jpg">
    <img src="docs/assets/screenshots/overview.jpg" alt="Prytinq screenshots: home, print preview, Print Studio, connection tools, settings">
  </picture>
</p>

## Features

- **Printing:** PDF, Word, text, photos and shared text with duplex, borderless, n-up and signature support.
- **Print Studio:** QR codes, barcodes, photo sheets, collages and calendars.
- **Scanning & OCR:** Scan to PDF/JPEG with margin trimming and offline OCR (English, Turkish); save, share or e-mail.
- **System Integration:** Android print service, resizable home-screen widgets, launcher shortcuts and Quick Settings tiles.
- **Maintenance:** Ink levels, page-left estimate, low-ink notifications, head cleaning and alignment wizard.
- **Connection Tools:** Wi-Fi Direct, printer AP joining, home-network setup guide, diagnostics and QR / NFC pairing.
- **Built-in Engines:** Unified Rust native core (`libprytinq_core.so`) with HPLIP (`hpcups`, `hpps`), Epson `ESC/P-R`, Gutenprint (Canon, Epson, Lexmark, PCL and more) and IPP / AirPrint / Mopria.
- **Localization & Themes:** 17 languages with in-app switching; light, dark and dynamic themes.

## Requirements

- Android 8.0 (API 26) or newer (built against API 36).
- `arm64-v8a`, `armeabi-v7a`, `x86_64` or `universal` APK from [Releases](https://github.com/mmetem55/Prytinq/releases/latest).
- A supported printer listed in **Settings → Printers → Supported printers**.

## Build

Requires JDK 17+, Android SDK 36, NDK `26.2.11394342`, CMake `3.22.1`, and Rust stable with `cargo-ndk` (`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`).

```bash
export JAVA_HOME=<JDK 17+>
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

See `docs/BUILDING.md` for signing, release checklist and per-ABI outputs.

## Documentation

| File | Contents |
|---|---|
| `docs/ARCHITECTURE.md` | Package map, print/scan flow and unified native core |
| `docs/BUILDING.md` | Toolchain, signing, tests and release outputs |
| `docs/FDROID.md` | F-Droid checklist and draft build recipe |
| `docs/THIRD-PARTY.md` | Bundled code, licenses and local changes |
| `docs/privacy-policy.md` | Privacy policy |
| `CONTRIBUTING.md` | Contribution guidelines |

## License

Developed by mmetem55. Licensed under the GNU General Public License, version 2 or later; see `LICENSE` and `NOTICE.md`.
Provided without warranty. Printer brand names belong to their respective owners.
