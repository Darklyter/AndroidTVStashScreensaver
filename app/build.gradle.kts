import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.stash.screensaver"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.stash.screensaver"
        minSdk = 21
        targetSdk = 36
        versionCode = 2
        versionName = "1.01"
    }

    buildTypes {
        release {
            // Gson maps the Stash GraphQL responses reflectively, so shrinking stays off until
            // the keep rules in proguard-rules.pro have been verified on a device.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    applicationVariants.all {
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "StashScreensaver.apk"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // core-ktx 1.19 / appcompat 1.8 require AGP 9.1 and compileSdk 37; these are the newest
    // releases that build against Android Gradle plugin 8.13 with compileSdk 36.
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Glide stays on 4.x and OkHttp on 4.x: both have 5.x releases with breaking API changes
    // (OkHttp 5 alone changes ResponseBody nullability), and neither buys this app anything.
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.14.0")
}
