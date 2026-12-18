plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val propVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
val propVersionName = (project.findProperty("versionName") as String?) ?: "1.0.0"

android {
    namespace = "com.muzrc.dpad"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.muzrc.dpad"
        minSdk = 26
        targetSdk = 35
        versionCode = propVersionCode
        versionName = propVersionName

        buildConfigField("String", "GITHUB_REPO", "\"MuzRC/Dpad\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlinOptions {
        jvmTarget = "21"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
