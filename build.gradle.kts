import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

group = "com.winterm"
version = "0.1.0"

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "com.winterm.MainKt"

        // JDK 21 分代 ZGC：将大日志刷屏期间的 GC 停顿压至 < 1 ms
        jvmArgs(
            "-XX:+UseZGC",
            "-XX:+ZGenerational",
            "-Xmx512m",
        )

        buildTypes.release.proguard {
            version.set("7.6.1")
            obfuscate.set(false)
            configurationFiles.from(project.file("proguard-rules.pro"))
        }

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "WinTermCompose"
            packageVersion = "0.1.0"
            description = "High-performance Windows 11 Terminal Emulator"
            modules("java.desktop", "java.datatransfer", "java.logging")
        }
    }
}
