import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zeusvision.auto4g"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.zeusvision.auto4g"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.3.1-daemon-keepalive"
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }

        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")

    // Embedded ADB client: no separate Shizuku application is required.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")

    // Required for same-device ADB pairing against Android's platform Conscrypt.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
}
