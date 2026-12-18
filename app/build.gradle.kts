import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Release signing, from keystore.properties next to settings.gradle.kts (never in the sources):
// storeFile, storePassword, keyAlias, keyPassword. Without it a release build is left unsigned.
val signing = rootProject.file("keystore.properties").takeIf { it.isFile }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

// The server a release build starts with: -Pzdroid.releaseServerUrl=http://… or the same line in
// gradle.properties / ~/.gradle/gradle.properties (not local.properties: findProperty ignores it).
val releaseServerUrl = (findProperty("zdroid.releaseServerUrl") as String?)?.trim().orEmpty()

android {
    namespace = "az.inci.zdroid"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        // A different id from the legacy app (az.inci.zdroid), so both can be installed side by side.
        applicationId = "az.inci.zdroid2"
        // The same oldest Android version as the legacy app (Android 6.0).
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Default server for a fresh install; changeable on the settings screen.
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"http://185.129.0.46:8040\"")
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("C:\\Users\\museyib\\StudioProjects\\zdroid.jks")
            storePassword = "Aa123456"
            keyAlias = "zdroid"
            keyPassword = "Aa123456"
        }
        create("release") {
            storeFile = file("C:\\Users\\museyib\\StudioProjects\\zdroid.jks")
            storePassword = "Aa123456"
            keyAlias = "zdroid"
            keyPassword = "Aa123456"
        }
        if (signing != null) {
            create("release") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Plain HTTP to a test server on the local network.
            manifestPlaceholders["cleartext"] = "true"
        }
        release {
            isMinifyEnabled = false
            // The API is served over plain HTTP: without cleartext Android refuses every request.
            manifestPlaceholders["cleartext"] = releaseServerUrl.startsWith("http://").toString()
            buildConfigField("String", "DEFAULT_SERVER_URL", "\"$releaseServerUrl\"")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        // java.time on Android 6-7 (API 23-25), which lack it.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

ksp {
    // Every database version's schema is kept in app/schemas (commit it): migrations are written
    // and checked against these files, so an app update never loses unsent documents.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // Urovo scanner API (android.device.ScanManager). Urovo devices have it in their system image,
    // so it is only compiled against; on other devices the app detects that it is missing.
    compileOnly(files("libs/platform_sdk_v4.1.0326.jar"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp.core)
    implementation(libs.gson)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.play.services.code.scanner)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

// A release build without a server URL would start pointing nowhere reachable.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        if (!releaseServerUrl.startsWith("http://")) {
            throw GradleException("Set zdroid.releaseServerUrl to the API's http:// address for a release build.")
        }
    }
}