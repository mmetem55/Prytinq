# Native code

All three C/C++ printer engines are compiled as static libraries by `CMakeLists.txt` and linked with the unified Rust core (`app/src/main/rust/`) into a single shared library: `libprytinq_core.so`.

| Directory | Static Target | Contents |
|---|---|---|
| `hpcups/` | `hpcups_engine` | HPLIP `prnt/hpcups` filter classes (vendored, marked `Android port` edits) |
| `hpcups_bridge/` | `hpcups_engine` | `cups_shim/` and `android_utils_shim.cpp` |
| `jpeg/` | `hpcups_engine` | libjpeg-turbo 2.1.5.1 as plain C |
| `escpr/` | `escpr_engine` | Epson ESC/P-R (`lib/`, `src/`), `escpr_session.*` |
| `gutenprint/` | `gutenprint_engine` | Gutenprint (`lib/`, `include/`), `filter/` glue, `bridge/gp_header.c` |

`prytinq_core.map` exports only `JNI_OnLoad` and `Java_com_mmetem55_prytinq_*`. All libraries are linked with 16 KB maximum page size, section garbage collection, and identical-code folding.
