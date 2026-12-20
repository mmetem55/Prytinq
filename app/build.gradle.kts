import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.mmetem55.prytinq"
    compileSdk = 36
    ndkVersion = "26.2.11394342"

    defaultConfig {
        applicationId = "com.mmetem55.prytinq"
        minSdk = 26
        targetSdk = 36
        versionCode = 20
        versionName = "0.2.2"

        vectorDrawables.useSupportLibrary = true
        externalNativeBuild {
            cmake {
                abiFilters("arm64-v8a", "armeabi-v7a", "x86_64")
                arguments("-DRUST_TARGET_DIR=${project.file("src/main/rust/target").absolutePath}")
            }
        }
    }

    // Native drivers
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // One APK per CPU family plus a universal APK that runs everywhere.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        create("release") {
            if (keystoreProps.containsKey("storeFile")) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile").removePrefix("../"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                // v1 too: some vendor installers are picky about APKs that carry only v2+ signatures.
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            if (keystoreProps.containsKey("storeFile")) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions")
    }

    buildFeatures {
        compose = true
    }

    // F-Droid
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    // App is fully localized (en default + tr); follow system locale automatically.
    androidResources {
        // generateLocaleConfig requires AGP 8.3+; lists supported locales for Android 13+ per-app language selector + auto system-locale match.
        generateLocaleConfig = false
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1,DEPENDENCIES,LICENSE*,NOTICE*}"
        resources.excludes += listOf("/META-INF/*.version", "/META-INF/com/android/build/gradle/*", "/DebugProbesKt.bin", "/META-INF/proguard/**")
        // Libraries are stored compressed: the APK is smaller; Android extracts them at install time.
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes += "**/x86/**"
    }
}

// The baseline-profile files are not reproducible across machines (F-Droid reproducible-builds guide).
tasks.whenTaskAdded {
    if (name.contains("ArtProfile")) enabled = false
}

// Each CPU-specific APK gets its own version code (base x 10 + n); the universal APK has the lowest.
androidComponents {
    onVariants { variant ->
        val abiCodes = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }?.identifier
            val base = output.versionCode.orNull ?: 0
            output.versionCode.set(base * 10 + (abiCodes[abi] ?: 0))
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.3.0")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    implementation("com.google.zxing:core:3.5.3")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}

// Build the unified Rust core staticlib (libprytinq_core.a) before CMake links libprytinq_core.so.
val rustDir = project.file("src/main/rust")
val buildRustCore = tasks.register<Exec>("buildRustCore") {
    workingDir = rustDir
    val ndkHome = System.getenv("ANDROID_NDK_HOME")
        ?: android.ndkDirectory.absolutePath
    environment("ANDROID_NDK_HOME", ndkHome)
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "-t", "armeabi-v7a",
        "-t", "x86_64",
        "--platform", "26",
        "build", "--release",
    )
}
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach {
    dependsOn(buildRustCore)
}
