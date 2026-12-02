import com.android.build.api.dsl.ApplicationExtension
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.secrets)
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

extensions.configure<ApplicationExtension> {
    namespace = "com.mochyy.mochymusic"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.mochymusic.kxmpzq"
        minSdk = 24
        targetSdk = 36
        versionCode = 74
        versionName = "8.3.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        val lastFmKey = System.getenv("LASTFM_API_KEY") ?: ""
        val lastFmSecret = System.getenv("LASTFM_SECRET") ?: ""
        buildConfigField("String", "LASTFM_API_KEY", "\"$lastFmKey\"")
        buildConfigField("String", "LASTFM_SECRET", "\"$lastFmSecret\"")

        fun libreFmStandIn(name: String) = MessageDigest.getInstance("MD5")
            .digest("$applicationId.librefm.$name".toByteArray()).joinToString("") { "%02x".format(it) }
        val libreFmKey = System.getenv("LIBREFM_API_KEY")?.takeIf { it.isNotEmpty() } ?: libreFmStandIn("key")
        val libreFmSecret = System.getenv("LIBREFM_SECRET")?.takeIf { it.isNotEmpty() } ?: libreFmStandIn("secret")
        buildConfigField("String", "LIBREFM_API_KEY", "\"$libreFmKey\"")
        buildConfigField("String", "LIBREFM_SECRET", "\"$libreFmSecret\"")

        val discordClientId = System.getenv("DISCORD_CLIENT_ID") ?: ""
        buildConfigField("String", "DISCORD_CLIENT_ID", "\"$discordClientId\"")
        manifestPlaceholders["discordRedirectScheme"] =
            if (discordClientId.isNotBlank()) "discord-$discordClientId" else "mochy-discord-unset"

        buildConfigField("Boolean", "IS_NIGHTLY", "false")
        buildConfigField("Long", "BUILD_TIME_MILLIS", "1762819200000L")
        buildConfigField("Boolean", "CAST_AVAILABLE", "false")
        buildConfigField("String", "ARCHITECTURE", "\"universal\"")
    }

    // Do not remove or modify these signingConfigs. They are necessary for building, installing,
    // and updating Android apps in AI Studio.
    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
            storeFile = file(keystorePath)
            storePassword = System.getenv("STORE_PASSWORD")
            keyAlias = "upload"
            keyPassword = System.getenv("KEY_PASSWORD")
        }
        create("debugConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("proguard-rules.pro")
            // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
            // AI Studio.
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles("proguard-rules.pro")
            // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
            // AI Studio.
            signingConfig = signingConfigs.getByName("debugConfig")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("test").assets.directories.add("$projectDir/schemas")
    }

dependencies {
    implementation(libs.hilt)
    ksp(libs.hilt.compiler)
}
}
