plugins {
    id("com.android.application")
}

android {
    namespace = "com.faizi.tvchannels"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.faizi.tvchannels"
        minSdk = 19
        targetSdk = 28
        versionCode = 10
        versionName = "1.9"
        ndk {
            abiFilters += listOf("armeabi-v7a")
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
}
