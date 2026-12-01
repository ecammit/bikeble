import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.dokka)
    `maven-publish`
}

group = "org.bikeble"
version = "0.1.0"

kotlin {
    explicitApi()

    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    androidLibrary {
        namespace = "org.bikeble"
        compileSdk = 37
        minSdk = 26
        withHostTest { }
        compilations.configureEach {
            compileTaskProvider.configure {
                compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
            }
        }
    }

    val xcf = XCFramework("BikeBleCore")
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "BikeBleCore"
            // A dynamic framework, so Xcode embeds the real binary rather than a stub that the App Store then wants a dSYM for.
            isStatic = false
            // Keep symbols and line tables in release builds so the framework gets a dSYM (App Store upload checks for it).
            freeCompilerArgs += "-g"
            xcf.add(this)
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

publishing {
    repositories {
        // A local, throw-away repository to verify the publications; swap for Maven Central when releasing.
        maven { name = "build"; url = uri(layout.buildDirectory.dir("repo")) }
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("bikeble")
            description.set("Kotlin Multiplatform BLE client and protocol documentation for a family of discontinued cycling computers.")
            url.set("https://github.com/CHANGE-ME/bikeble")
            licenses {
                license {
                    name.set("The Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                }
            }
            scm { url.set("https://github.com/CHANGE-ME/bikeble") }
        }
    }
}
