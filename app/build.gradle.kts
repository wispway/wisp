import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
}

val releaseKeystoreProps = Properties().apply {
    val propFile = rootProject.file("keystore.properties")
    if (propFile.isFile) propFile.inputStream().use { load(it) }
}

fun signingProp(propKey: String, envKey: String): String? =
    releaseKeystoreProps.getProperty(propKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStorePath = signingProp("storeFile", "WISP_STORE_FILE")
val releaseStoreFile = releaseStorePath?.let { path ->
    val raw = File(path)
    if (raw.isAbsolute) raw else rootProject.file(path)
}?.takeIf { it.isFile }
val releaseStorePassword = signingProp("storePassword", "WISP_STORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "WISP_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "WISP_KEY_PASSWORD")
val hasFormalReleaseSigning = releaseStoreFile != null &&
    !releaseStorePassword.isNullOrEmpty() &&
    !releaseKeyAlias.isNullOrEmpty() &&
    !releaseKeyPassword.isNullOrEmpty()

if (providers.gradleProperty("wispRequireReleaseSigning").isPresent && !hasFormalReleaseSigning) {
    error("Formal release signing required (-PwispRequireReleaseSigning) but keystore.properties or WISP_* env vars are missing.")
}

val abiSplits = providers.gradleProperty("wispAbiSplits").isPresent
val targetReleaseAbi = providers.gradleProperty("wispAbi").orNull?.trim()?.takeIf { it.isNotEmpty() } ?: "arm64-v8a"

android {
    namespace = "com.wisp.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wisp.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 53
        versionName = "2.10.1"
    }

    if (abiSplits) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86_64")
                isUniversalApk = false
            }
        }
    }

    signingConfigs {
        if (hasFormalReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            if (!abiSplits) {
                ndk { abiFilters += targetReleaseAbi }
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (hasFormalReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            if (!abiSplits) {
                // ARM translation on x86 emulators cannot run all Go runtime instructions.
                ndk { abiFilters += if (providers.gradleProperty("wispEmulator").isPresent) "x86_64" else "arm64-v8a" }
            }
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/DEPENDENCIES",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "**/lib/*/libc++_shared.so",
            )
        }
        jniLibs {
            // Compress native libs in the APK (libbox.so is ~82 MB uncompressed on arm64).
            useLegacyPackaging = true
            pickFirsts += setOf("**/liblibbox.so")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

}

dependencies {
    implementation(project(":core"))
    implementation(files("libs/libbox.aar"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.datastore.preferences)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}
