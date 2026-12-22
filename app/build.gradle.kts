plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Stable release key, supplied by CI from GitHub Secrets (see .github/workflows/release.yml).
// Without it (local builds), release builds fall back to the debug key as before.
val releaseKeystore = System.getenv("ANDROID_KEYSTORE_FILE")?.let(::file)?.takeIf { it.isFile }

// CI passes an ever-increasing build number so each APK installs over the previous one.
val buildNumber = System.getenv("VERSION_CODE")?.toIntOrNull()

android {
    namespace = "com.tk.toolkit.tv"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.tk.toolkit.tv"
        minSdk = 28
        targetSdk = 37
        versionCode = buildNumber ?: 1
        versionName = if (buildNumber != null) "1.0.$buildNumber" else "1.0"
        // TVs are ARM: leave out the x86 builds of the FFmpeg decoder.
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }

    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                val password = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                storeFile = releaseKeystore
                storePassword = password
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                // A PKCS12 keystore has a single password for the store and its key.
                keyPassword = password
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
            // SMB libraries (Windows shared folders) for the video player.
            proguardFiles("proguard-rules.pro")
            // Personal sideloaded app: the CI release key when available, else the debug key
            // so local release builds install over debug builds.
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    lint {
        // Media3 marks much of its API "unstable" (it may change between versions); the version is pinned.
        disable += "UnsafeOptInUsageError"
    }
    packaging {
        resources {
            // Duplicate metadata from the SMB libraries' Java dependencies.
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.tv.material)
    implementation(libs.androidx.profileinstaller)
    // QR code of the settings backup.
    implementation(libs.zxing.core)
    // Video player: Media3 (the TV's own decoders), FFmpeg for the audio formats the TV can't
    // decode, and SMB to read the PC's shared folder over Wi-Fi.
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.ffmpeg)
    // smbj with a patched login, so guests get in when the PC requires signing: see
    // third_party/smbj-patch. Its own dependencies are listed by hand, and the unpatched smbj
    // that dcerpc asks for is left out.
    implementation(files("libs/smbj-0.15.0-toolkit.jar"))
    implementation(libs.asn.one)
    implementation(libs.mbassador)
    implementation(libs.slf4j.api)
    implementation(libs.bouncycastle)
    implementation(libs.smbj.rpc) {
        exclude(group = "com.hierynomus", module = "smbj")
    }
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}