plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.liquidtv.launcher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.liquidtv.launcher"
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "1.7.9"
        // TVs are ARM. Leaving out x86 keeps Conscrypt's native library from doubling the APK.
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    packaging {
        // BouncyCastle is only used to make one X.509 certificate; its post-quantum tables are dead weight.
        resources.excludes += listOf("org/bouncycastle/pqc/**", "org/bouncycastle/x509/**")
    }

    // Where the developer's key lies and its password are only told for a release; any other build gets the debug key.
    val releaseKey = System.getenv("LIQUIDTV_KEYSTORE")
    if (releaseKey != null) signingConfigs.create("release") {
        storeFile = file(releaseKey)
        storePassword = System.getenv("LIQUIDTV_KEY_PASSWORD")
        keyAlias = "androiddebugkey"
        keyPassword = storePassword
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName(if (releaseKey != null) "release" else "debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
    // Real org.json for unit tests (the Android stub returns nulls there).
    testImplementation("org.json:json:20240303")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")
    // Own-TV setup: pair with the TV's Wireless debugging and grant LiquidTV's permissions (Apache-2.0).
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
}
