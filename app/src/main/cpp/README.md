# Native code

Three shared libraries built by `CMakeLists.txt`; see `docs/ARCHITECTURE.md` for how Kotlin calls them and `docs/THIRD-PARTY.md` for sources and licenses.

| Directory | Library | Contents |
|---|---|---|
| `hpcups/` | `libhpcups_bridge.so` | HPLIP `prnt/hpcups` filter classes (vendored, marked `Android port` edits) |
| `hpcups_bridge/` | same | `hpcups_jni.cpp` (pipe and worker thread around the filter), `cups_shim/` (stand-ins for the CUPS raster and PPD calls), `android_utils_shim.cpp` |
| `jpeg/` | same | libjpeg-turbo 2.1.5.1 as plain C |
| `escpr/` | `libescprbridge.so` | Epson ESC/P-R (`lib/`, `src/`), `escpr_session.*`, `escpr_jni.cpp` |
| `gutenprint/` | `libgutenprintbridge.so` | Gutenprint (`lib/`, `include/`), `filter/` glue, `bridge/gp_jni.cpp` |

Driver classes of `hpcups` that need HP's closed plugins (`ljzjstream`, `ljzxstream`) are not built.
`hpps` (PostScript printers) is implemented in Kotlin (`driver/hp/PostScriptWriter.kt`).
Libraries are linked with 16 KB maximum page size, section garbage collection and identical-code folding.
