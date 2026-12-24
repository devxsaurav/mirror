plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val resolvedVersionName = (project.findProperty("mirrorVersionName") as String?)
    ?.trim()
    ?.removePrefix("v")
    ?.ifEmpty { null }
    ?: "0.5.3"

val resolvedVersionCode = (project.findProperty("mirrorVersionCode") as String?)
    ?.trim()
    ?.toIntOrNull()
    ?: run {
        val parts = resolvedVersionName.substringBefore('-').split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 3
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        (major * 10000 + minor * 100 + patch).coerceAtLeast(1)
    }

android {
    namespace = "com.personal.mirror.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.personal.mirror.tv"
        manifestPlaceholders["appLabel"] = "Mirror TV"
        minSdk = 24
        targetSdk = 36
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
        vectorDrawables.useSupportLibrary = true
    }

    buildTypes {
        release {
            // R8 minification + resource shrinking keeps the TV APK and DEX footprint small
            // for low-RAM Android TV sticks (1–1.5 GB RAM, 8 GB eMMC).
            isMinifyEnabled = true
            isShrinkResources = true
            // Sign with the debug key so the release APK can be sideloaded on Fire TV
            // without needing a separate keystore.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        create("beta") {
            initWith(getByName("release"))
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release", "debug")
            manifestPlaceholders["appLabel"] = "Mirror TV Beta"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core-data"))
    implementation(project(":core-player"))
    implementation(project(":core-cast"))

    // Lean Compose stack (no Material 3 phone component bloat, no media3-transformer/downloads)
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")

    // Image loading (configured with RGB_565, 10% mem cache, 40 MB disk cache)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Media3 UI (SurfaceView PlayerView; NO media3-transformer)
    implementation("androidx.media3:media3-ui:1.11.1")

    // Compact QR encoder only (R8 strips unused barcode formats in release)
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.14.1")
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
