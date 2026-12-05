plugins {
    alias(libs.plugins.android.application)
    // AGP 9 has built-in Kotlin support: do NOT apply org.jetbrains.kotlin.android.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.example.nicotv"
    compileSdk {
        // Compose 1.13 (BOM 2026.12.00) requires compileSdk 37.1; targetSdk stays 36.
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.example.nicotv"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // No ndk.abiFilters: keep armeabi-v7a (the TV is 32-bit) plus everything else.
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug") // sideload only; same key as debug so `adb install -r` keeps data/login
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.tv.material)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    // OkHttp 5 resolves to the Android variant (PSL lives in Android assets); JVM unit tests need the JVM jar.
    testImplementation(libs.okhttp.jvm)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Live-network tests (LiveApiTest) only run with:  ./gradlew testDebugUnitTest -PliveApi=true
// (or env NICOTV_LIVE_API=true). Plain `./gradlew test` never touches the network.
val liveApi = (project.findProperty("liveApi")?.toString() ?: System.getenv("NICOTV_LIVE_API")) == "true"
tasks.withType<Test>().configureEach {
    systemProperty("nicotv.liveApi", liveApi.toString())
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
    }
}
