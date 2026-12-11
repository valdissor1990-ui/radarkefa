plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

import java.util.Properties

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val kefaBaseUrl = (project.findProperty("KEFA_BASE_URL") as String?) ?: "https://kefa.example.com"
val expectedCert = (project.findProperty("KEFA_CERT_SHA256") as String?) ?: ""
val webviewLogin = (project.findProperty("KEFA_WEBVIEW_LOGIN") as String?)?.toBooleanStrictOrNull() ?: false
val otaOwner = (project.findProperty("OTA_OWNER") as String?) ?: "valdissor1990-ui"
val otaRepo = (project.findProperty("OTA_REPO") as String?) ?: "radarkefa"
val buildVersionCode = (project.findProperty("VERSION_CODE") as String?)?.toIntOrNull() ?: 1
val buildVersionName = (project.findProperty("VERSION_NAME") as String?) ?: "1.0.$buildVersionCode"

android {
    namespace = "ru.kefa.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.kefa.app"
        minSdk = 26
        targetSdk = 36
        versionCode = buildVersionCode
        versionName = buildVersionName

        buildConfigField("String", "BASE_URL", "\"$kefaBaseUrl\"")
        buildConfigField("String", "EXPECTED_CERT_SHA256", "\"$expectedCert\"")
        buildConfigField("boolean", "WEBVIEW_LOGIN", webviewLogin.toString())
        buildConfigField("String", "OTA_OWNER", "\"$otaOwner\"")
        buildConfigField("String", "OTA_REPO", "\"$otaRepo\"")
        // x86-библиотеки нужны только эмулятору: без них APK вдвое меньше.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        manifestPlaceholders["webviewLoginEnabled"] = webviewLogin.toString()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            isMinifyEnabled = false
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

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/*.kotlin_module")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("com.google.android.gms:play-services-location:21.4.0")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.maplibre.gl:android-sdk:13.8.0")
    implementation(project(":core"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
