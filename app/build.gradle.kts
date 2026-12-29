plugins {
    id("com.android.application")
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.secrets)
    alias(libs.plugins.google.services)
}

android {
    namespace = "com.mochyy.mochymusic"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mochyy.mochymusic"
        minSdk = 26
        targetSdk = 36
        versionCode = 108
        versionName = "1.6.10"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }

        val webClientFromGoogleServices: String? = file("google-services.json")
            .takeIf { it.isFile }
            ?.let { gsFile ->
                runCatching {
                    val root = groovy.json.JsonSlurper().parse(gsFile) as? Map<*, *>
                    val clients = root?.get("client") as? List<*> ?: return@runCatching null
                    val matchingClient = clients.firstOrNull { entry ->
                        val info = (entry as? Map<*, *>)?.get("client_info") as? Map<*, *>
                        val androidInfo = info?.get("android_client_info") as? Map<*, *>
                        androidInfo?.get("package_name") == "com.mochyy.mochymusic"
                    } as? Map<*, *>
                    val oauthClients = matchingClient?.get("oauth_client") as? List<*>
                    oauthClients
                        ?.mapNotNull { it as? Map<*, *> }
                        ?.firstOrNull { (it["client_type"] as? Number)?.toInt() == 3 }
                        ?.get("client_id") as? String
                }.getOrNull()
            }

        val googleWebClientId = (
            providers.gradleProperty("GOOGLE_WEB_CLIENT_ID").orNull?.takeIf { it.isNotBlank() }
                ?: System.getenv("GOOGLE_WEB_CLIENT_ID")?.takeIf { it.isNotBlank() }
                ?: rootProject.file(".env").takeIf { it.isFile }?.useLines { lines ->
                    lines.map { it.trim() }
                        .firstOrNull { it.startsWith("GOOGLE_WEB_CLIENT_ID=") }
                        ?.substringAfter("=")
                        ?.trim()
                        ?.trim('"')
                        ?.takeIf { it.isNotBlank() }
                }
                ?: webClientFromGoogleServices?.takeIf { it.isNotBlank() }
                ?: ""
            ).trim().replace("\\", "\\\\").replace("\"", "\\\"")

        manifestPlaceholders["discordRedirectScheme"] = "aslbeats"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        buildConfigField("boolean", "IS_NIGHTLY", "false")
        buildConfigField("String", "ARCHITECTURE", "\"universal\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        buildConfigField("String", "LASTFM_API_KEY", "\"\"")
        buildConfigField("String", "LASTFM_SECRET", "\"\"")
        buildConfigField("String", "LIBREFM_API_KEY", "\"\"")
        buildConfigField("String", "LIBREFM_SECRET", "\"\"")
        buildConfigField("String", "DISCORD_CLIENT_ID", "\"\"")

        ksp {
            arg("room.schemaLocation", "$projectDir/schemas")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Do not remove or modify this comment. It is used to generate release builds by
            // AI Studio.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    sourceSets {
        getByName("debug").assets.srcDirs("$projectDir/schemas")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

secrets {
    propertiesFileName = ".env"
    defaultPropertiesFileName = ".env.example"
    ignoreList.add("GOOGLE_WEB_CLIENT_ID")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.animation.ExperimentalAnimationApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview"
        )
    }
}

dependencies {
    implementation(libs.guava)
    implementation(libs.coroutines.guava)
    implementation(libs.activity)
    implementation(libs.hilt.navigation)
    implementation(libs.datastore)
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.util)
    implementation(libs.compose.animation)
    implementation(libs.compose.reorderable)
    implementation(libs.viewmodel)
    implementation(libs.viewmodel.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.material3)
    implementation(libs.palette)
    implementation(libs.materialKolor)
    implementation(libs.appcompat)
    implementation(libs.coil)
    implementation(libs.coil.svg)
    implementation(libs.coil.network.okhttp)
    implementation(libs.shimmer)

    implementation(libs.media3)
    implementation(libs.media3.session)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.ui)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.ffmpeg)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.database)
    implementation(libs.media3.datasource)

    implementation(libs.room.runtime)
    implementation(libs.tinypinyin)
    ksp(libs.room.compiler)
    implementation(libs.room.ktx)

    implementation(libs.hilt)
    ksp(libs.hilt.compiler)

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.client.encoding)
    implementation(libs.ktor.serialization.json)
    implementation(libs.okhttp.dnsoverhttps)
    implementation(libs.json)

    implementation(platform("io.github.jan-tennert.supabase:bom:3.0.3"))
    implementation("io.github.jan-tennert.supabase:auth-kt")
    implementation("io.github.jan-tennert.supabase:functions-kt")
    implementation("io.ktor:ktor-client-android:3.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    coreLibraryDesugaring(libs.desugaring)

    implementation(libs.timber)
    implementation(libs.lottie.compose)
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation(libs.work.runtime.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.webkit)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.appcheck.recaptcha)
    implementation(libs.firebase.appcheck.debug)
    implementation(libs.play.services.ads)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.play.services.auth)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.room.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.runner)
}

val copyDebugApkToRoot = tasks.register("copyDebugApkToRoot") {
    val debugApkDir = layout.buildDirectory.dir("outputs/apk/debug")
    val destinationApk = rootProject.layout.projectDirectory.file("app-debug.apk")
    outputs.file(destinationApk)
    doLast {
        val dir = debugApkDir.get().asFile
        val src = listOf("app-universal-debug.apk", "app-debug.apk")
            .map { File(dir, it) }
            .firstOrNull { it.exists() }
        if (src != null) {
            src.copyTo(destinationApk.asFile, overwrite = true)
        }
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    finalizedBy(copyDebugApkToRoot)
}
