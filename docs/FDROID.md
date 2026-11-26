# F-Droid

How the source tree meets the [F-Droid Inclusion Policy](https://f-droid.org/docs/Inclusion_Policy/), and what is left for a submission.

## Checklist from the policy

| Requirement | State |
|---|---|
| FLOSS license, public source | GPL-2.0-or-later, [LICENSE](../LICENSE), this repository |
| Only FOSS dependencies | AndroidX/Compose, Kotlin, ZXing, Tesseract4Android (JitPack); no Google Play Services, Firebase or other proprietary SDK |
| No ads, no tracking | None. No analytics or crash reporting library; the debug log stays on the device until the user exports it |
| No prebuilt executables in the tree | None. `.jar`, `.aar`, `.so` are not committed; native code is built from `app/src/main/cpp` with the NDK. Binary data is listed in [THIRD-PARTY.md](THIRD-PARTY.md) |
| No download of executable code | The app downloads nothing. Models that need HP's closed-source plugin are marked unavailable |
| No third-party trademarks or non-free assets | Printer-maker logos are not bundled; makers appear as names |
| FOSS toolchain | Gradle (wrapper pinned by SHA-256), Android SDK, NDK 26.2, CMake 3.22.1, JDK 17 or newer |
| Unique application ID | `com.mmetem55.prytinq` |
| Build works without secrets | Without `keystore.properties` the release APKs are built unsigned |
| Version tags | Tag each release `vVERSION`, for example `v0.2.1` |
| Store metadata in the repo | `fastlane/metadata/android/` (en-US and tr-TR): title, short and full description, icon, screenshots, `changelogs/<versionCode>.txt` |

## Build settings for reproducibility

- `dependenciesInfo` is off, so no Google-signed dependency block is added to the APK.
- ART baseline-profile tasks are disabled; their output is not reproducible across machines.
- The CMake build passes `-ffile-prefix-map` and `-Wl,--build-id=none`, so build paths do not end up in the native libraries.
- NDK, CMake, AGP, Kotlin and Compose versions are pinned.

Reproducibility against a developer-signed APK is not verified yet. If it is wanted, add `Binaries:` and `AllowedAPKSigningKeys:` to the metadata, build the release with the same NDK and compare with `diffoscope`.

## Versions

`versionCode` in `app/build.gradle.kts` is the base (19). The Gradle script publishes `base * 10 + n` per CPU family: armeabi-v7a 1, arm64-v8a 2, x86_64 3 (universal 0). The F-Droid recipe uses one build per family and the same `VercodeOperation`.

## Test build

`fdroid lint` is clean and `fdroid build` (fdroidserver 2.4.6, tag `v0.2.1`, arm64-v8a, version code 192) built the APK: source scanner clean, Gradle 8.13, NDK r26c (`26.2.11394342`), JDK 21. This ran on a developer machine, not on the F-Droid build server. Local setup notes:

- Put `config.yml` with `sdk_path` and `ndk_paths: {r26c: <sdk>/ndk/26.2.11394342}` next to `metadata/`.
- Copy `config/` from fdroiddata (categories and anti-features).
- The data directory must be a git repository, and the `Repo:` URL must be reachable (a `file://` URL works for tests).
- A pip install of fdroidserver does not ship `gradlew-fdroid`; copy it from the 2.4.6 source next to the package.

## Submitting

The build recipe is [fdroid/com.mmetem55.prytinq.yml](fdroid/com.mmetem55.prytinq.yml). It has not been submitted. Steps ([quick start guide](https://f-droid.org/docs/Submitting_to_F-Droid_Quick_Start_Guide/)):

1. Tag the release commit (`v0.2.1`) and push the tag.
2. Fork <https://gitlab.com/fdroid/fdroiddata>, copy the recipe to `metadata/com.mmetem55.prytinq.yml`.
3. `fdroid lint com.mmetem55.prytinq` and `fdroid build -v -l com.mmetem55.prytinq`.
4. Open a merge request and answer the reviewers.

Points the reviewers may raise: the app asks for `INTERNET` (it talks to printers over HTTP/IPP on the local network, cleartext allowed for that reason), and the NDK version has to exist on the build server.
