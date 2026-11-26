# Third-party code

Prytinq is GPL-2.0-or-later. Bundled components and local changes are listed here; full license texts are in `app/src/main/assets/licenses/` and in the app (Settings → About → Open-source licenses). Vendored sources keep their original headers.

## Native libraries (`app/src/main/cpp`)

### HPLIP `prnt/hpcups` 3.26.6 (`hpcups/`)

Source: https://sourceforge.net/projects/hplip/. Licensed per file: HP's BSD-3-clause-style license for most files; GPL-2.0-or-later for `ErnieFilter`, `common_defines.h`, `Hbpl1_Wrapper`, `genPCLm`; IJG license for `jccolor.c`, `jdatadbf.c`. Files without a header (data tables) belong to the same release.

Local changes are marked `Android port` in the source: no `main()`, in-process entry point, raster input from a pipe, output to a sink callback, an uninitialised variable fixed, a few include renames. `hpcups_bridge/` (JNI bridge, CUPS shim, utils shim) is original code.

Not bundled: HP's closed-source plugins (`lj.so`, `hbpl1.so`) and the classes that need them (`LJZjStream`, `LJZxStream`, `ModeJbig`). Models that need them are listed as unsupported.

### libjpeg-turbo 2.1.5.1 (`jpeg/`)

IJG + BSD-3-Clause + zlib (see `jpeg/LICENSE.md`, `jpeg/README.ijg`). Built as plain C without SIMD (`jconfig.h` has `WITH_SIMD` off). Used by the HPLIP `Hbpl1`, `QuickConnect` and `LJJetReady` classes.

### Epson ESC/P-R driver (`escpr/`)

Source: Seiko Epson `epson-inkjet-printer-escpr` (https://support.epson.net/linux/Printer/LSB_distribution_pages/en/escpr.php). GPL-2.0-or-later, © Seiko Epson Corporation 2000-2016. Changes: `SendCommand()` in `epson-escpr-api.c` writes through a sink callback; `escpr_session.{h,c}` turns the filter's `main()` into a re-entrant session API; `escpr_platform.c` replaces the Linux helpers; `escpr_jni.cpp` is the JNI bridge. Not bundled: the CUPS wrapper and the PPD files.

### Gutenprint 5.3.5 (`gutenprint/`)

Source: https://sourceforge.net/projects/gimp-print/. GPL-2.0-or-later. `lib/` and `include/` are upstream; XML data in `assets/gutenprint/xml/` is upstream `src/xml`. `filter/gp_filter.c` is `rastertogutenprint.c` with `main()` renamed, output to a sink callback, raster input from `fd:N`, per-job state reset and a cancel hook. `filter/gp_*.c`, `filter/cups/*.h` and `bridge/gp_jni.cpp` are original code.

## Kotlin ports

`scan/backend/HpMux.kt` and `HpSclBackend.kt` port parts of HPLIP 3.23.12 (`io/hpmud/mlc.c`, `dot4.c`, `musb.c`, `scan/sane/scl.c`, `sclpml.c`, `mfpdtf.c`, `hpmud.c`). Those files are under the MIT license:

```
(c) 2001-2007 Copyright HP Development Company, LP

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies
of the Software, and to permit persons to whom the Software is furnished to do
so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```

Authors named in the HPLIP headers: David Paschal, Don Welch, David Suffield. Differences from HPLIP: images are fetched uncompressed, line art is thresholded on the phone, the PML channel is not opened (no duplex feeder), and the OfficeJet Pro 1150/1170 and PML-class scanners are not supported.

## Libraries (Gradle and bundled data)

| Component | License |
|---|---|
| AndroidX, Jetpack Compose, Material icons | Apache-2.0 |
| Kotlin, kotlinx.coroutines | Apache-2.0 |
| Tesseract4Android, Tesseract, Leptonica, tessdata_fast (`eng`, `tur`) | Apache-2.0 (Leptonica BSD-2-Clause) |
| ZXing core | Apache-2.0 |

## Brand logos

None are bundled. Printer makers are shown by name and a letter badge, because their logos are trademarks of their owners (F-Droid inclusion policy: no third-party trademark use without permission). Prytinq is not affiliated with or endorsed by any printer maker.

## Binary data files in the source tree

| File | Origin |
|---|---|
| `app/src/main/assets/tessdata/eng.traineddata`, `tur.traineddata` | Unmodified `tessdata_fast` models from <https://github.com/tesseract-ocr/tessdata_fast> (Apache-2.0). Data, not executable code. |
| `app/src/main/assets/printers.json`, `escpr_models.json`, `gutenprint/catalog.json`, `gutenprint/xml/` | Generated from the HPLIP, Epson ESC/P-R and Gutenprint driver data listed above (GPL-2.0-or-later). |

No `.jar`, `.aar`, `.so` or other prebuilt executable is committed. Native code is built from the C and C++ sources in `app/src/main/cpp` with the NDK.

## License consequence

The native libraries link GPL-2.0-or-later code into the app, so the combined work is distributed under GPL-2.0-or-later and the complete corresponding source must be available to recipients. This is a description, not legal advice.
