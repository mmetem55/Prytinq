# Architecture

Single-module Android app (`app/`), package `com.mmetem55.prytinq`, UI in Jetpack Compose, drivers partly native (C/C++ through JNI).

## Package map (`app/src/main/java/com/mmetem55/prytinq`)

| Package | Role |
|---|---|
| (root) | `MainActivity`, `HpPrintApplication` (process-wide singletons), `AppPrefs`, `LocaleHelper`, `LogExport` |
| `ui`, `ui/screens`, `ui/theme` | View models and Compose screens; `Components.kt` holds shared widgets |
| `print` | `PrintEngine` (one job from pages to printer bytes), `PrintSettings`, `DocumentImporter`, `Signature`, Android print service |
| `print/render` | Page sources, sheet planning (n-up, duplex), `JobRenderer` (pages to raster) |
| `print/queue` | Serial `JobQueue` and the foreground `PrintQueueService` |
| `print/ink` | Ink estimate, page sampling, low-ink notifications |
| `print/convert` | Office / RTF / PDF text conversion for import |
| `printer` | `PrinterHub` (active printer, target selection, ink and status loops), `PrinterProfile`, `Brand` |
| `driver/hp` | HPLIP hpcups (JNI), hpps PostScript, HP status, maintenance, model catalog |
| `driver/epson` | Epson ESC/P-R (JNI), model catalog, remote status |
| `driver/gutenprint` | Gutenprint (JNI): Canon, Epson, Lexmark, PCL and more; catalog and profiles |
| `driver/ipp` | IPP client, PWG raster, IPP printer profiles (AirPrint, Mopria) |
| `driver/escpos` | ESC/POS profiles for Bluetooth receipt printers |
| `driver/common` | CUPS-style headers shared by the raster drivers |
| `transport/usb` | USB host access and bulk transfers |
| `transport/net` | mDNS discovery, raw sockets, Canon BJNP, SNMP |
| `transport/bluetooth` | Paired-printer access and ESC/POS status |
| `transport/wifi` | Wi-Fi Direct, join a printer's network, HP Wi-Fi setup, diagnostics, QR / NFC payloads |
| `scan`, `scan/backend`, `scan/export` | Scanner discovery and protocols (eSCL, HP LEDM, HP SCL, Epson ESC/I), page export (PDF, DOCX, images), OCR |
| `create` | Print Studio: QR and barcode encoders, layouts, PDF output |
| `catalog` | Supported-printer list |
| `report` | Problem reports (anonymised, shared only on request) |
| `widget` | Home-screen widgets, tiles, shortcuts |

## Print flow

1. A document arrives from the picker, a share intent or the Android print service (`DocumentImporter` / `PrytinqPrintService`).
2. `PrinterViewModel` or the service enqueues a job in `JobQueue` (one job at a time).
3. `PrintEngine` asks `PrinterHub.currentTarget()` for a `PrintTarget` (HP USB, Epson, Gutenprint, IPP, Bluetooth, raw socket).
4. `JobRenderer` renders each sheet to raster; the target's driver turns rows into printer bytes; a `transport` sends them.

## Scan flow

`ScanViewModel` → `ScannerLocator` picks a backend for the active printer → backend returns page images → `ScanExport` writes PDF / DOCX / image files.

## Native code (`app/src/main/rust` + `app/src/main/cpp`)

All three printer engines (`hpcups_engine`, `escpr_engine`, `gutenprint_engine`) are compiled as static C/C++ libraries and linked behind a single Rust core (`libprytinq_core.so`).

| Layer | Sources | Kotlin side |
|---|---|---|
| `libprytinq_core.so` | `app/src/main/rust/` (`engine.rs`, `pipe.rs`, `sink.rs`, `drivers/*.rs`, `lib.rs`) | `driver.core.PrytinqCoreNative` |
| `hpcups_engine` (static) | `hpcups/` (HPLIP), `hpcups_bridge/` (CUPS shim), `jpeg/` | `driver.hp.HpcupsNative` |
| `escpr_engine` (static) | `escpr/` (Epson) | `driver.epson.EscprNative` |
| `gutenprint_engine` (static) | `gutenprint/` (`bridge/gp_header.c`) | `driver.gutenprint.GutenprintNative` |

JNI function names contain the Kotlin package path; rename a native class together with its C symbols.

## Data files (`app/src/main/assets`)

`printers.json` (HP models), `escpr_models.json` (Epson models), `gutenprint/` (catalog and XML data), `tessdata/` (OCR language data), `licenses/` (texts shown in the app).

## Adding printer support

- New model of a supported family: add it to the matching catalog file in `assets/`.
- New protocol: add a driver package under `driver/`, a `PrintTarget` in `printer/PrinterHub.kt`, and a branch in `print/PrintEngine.kt`.
