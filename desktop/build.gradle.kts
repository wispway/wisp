import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.foundation)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
}

val bundledResources = layout.buildDirectory.dir("bundledResources")
val stageWindowsEngine by tasks.registering(Sync::class) {
    from("bin") {
        include("sing-box.exe", "wisp-service.exe")
        into("windows")
    }
    into(bundledResources)
}

tasks.matching { it.name == "prepareAppResources" }.configureEach {
    dependsOn(stageWindowsEngine)
}

compose.desktop {
    application {
        mainClass = "com.wisp.desktop.MainKt"
        jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
        nativeDistributions {
            appResourcesRootDir.set(bundledResources)
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Wisp"
            packageVersion = project.file("src/main/resources/desktop-version.txt").readText().trim()
            description = "Wisp Personal Proxy Client for Windows"
            vendor = "Wisp"
            includeAllModules = false
            modules("java.instrument", "java.logging", "java.naming", "java.net.http", "jdk.crypto.ec", "jdk.httpserver", "jdk.unsupported")
            windows {
                iconFile.set(project.file("src/main/resources/icons/wisp.ico"))
                menuGroup = "Wisp"
                shortcut = true
                perUserInstall = true
                dirChooser = true
                upgradeUuid = "3c6d2c19-7a91-4d8e-8f55-7a36e2f8c230"
            }
        }
    }
}
