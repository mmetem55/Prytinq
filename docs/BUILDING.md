# Building

## Toolchain

- JDK 17 or newer, Android SDK platform 36, NDK 26.2.11394342, CMake 3.22.1, Gradle 8.13 (use the wrapper: `./gradlew`; AGP 8.6, Kotlin 1.9.24), Rust stable with `cargo-ndk` and targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`.
- `android.suppressUnsupportedCompileSdk=36` is set in `gradle.properties` because AGP 8.6 predates API 36.

## Commands

```
./gradlew assembleRelease        # APKs in app/build/outputs/apk/release/
./gradlew assembleDebug          # debug build, application id suffix .debug
./gradlew testDebugUnitTest      # JVM tests (QR, barcode, pairing payloads)
```

`assembleRelease` produces four APKs from one source tree: `arm64-v8a`, `armeabi-v7a`, `x86_64` and `universal`.
Version codes are `versionCode * 10 + n` (universal 0, armeabi-v7a 1, arm64-v8a 2, x86_64 3).

## Signing

Create `keystore.properties` in the project root (not committed):

```
storeFile=../your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Release builds use v2 and v3 signatures. Verify with `apksigner verify --print-certs <apk>`.

## Debug-only helpers

`app/src/debug` contains two activities used for visual checks on an emulator: `InfoPreviewActivity` (device info rows) and `WidgetHostActivity` (hosts both widgets at several sizes). They are not part of release builds.

## Release checklist

1. `./gradlew testDebugUnitTest assembleRelease`
2. Check native alignment of 64-bit libraries (`readelf -lW`, LOAD align 0x4000).
3. `apksigner verify` every APK.
