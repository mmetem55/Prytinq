# Contributing

- Kotlin, Jetpack Compose, Material 3. Target one change per pull request.
- Keep comments short: one line, two at most. Explain why, not what.
- User-visible text lives in `app/src/main/res/values*/strings.xml`. Add new keys to `values/` (English) and `values-tr/` at least; missing keys fall back to English.
- Resource name prefixes: `tools_` (connection tools), `studio_` (Print Studio), `widget_`, `report_`, `scansend_`, `maint_`, `inkest_`, `printopt_`, `notif_`, `doc_`, `s_` (settings), `l_` (licenses), `cat_` (supported printers).
- Native code under `app/src/main/cpp` keeps the upstream headers and licenses; see [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md) before touching vendored files.
- Run `gradle testDebugUnitTest` and `gradle assembleRelease` before sending a change.
- The project is GPL-2.0-or-later; contributions are accepted under the same terms.
