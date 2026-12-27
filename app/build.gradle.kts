plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNum = ((project.findProperty("buildNum") ?: project.findProperty("buildNumber")) as String?)
    ?.toIntOrNull()
    ?: System.getenv("BUILD_NUMBER")?.toIntOrNull()
    ?: 1

android {
    namespace = "com.terraguard.floodrisk"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.terraguard.floodrisk"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNum
        versionName = "2.0.$buildNum"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("terraguard-debug.keystore")
            storePassword = "terraguard123"
            keyAlias = "terraguard"
            keyPassword = "terraguard123"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Open-source MapView (No API key required)
    implementation("org.osmdroid:osmdroid-android:6.1.18")

    // Networking for AWS Terrarium Elevation Tiles & GitHub Releases Auto-Updater
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Native Android GPS Location
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // Local Unit Tests (JUnit 4)
    testImplementation("junit:junit:4.13.2")
}
