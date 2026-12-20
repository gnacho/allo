import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    androidTarget()
    jvm("desktop")
    jvmToolchain(17)

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(libs.material.icons.core)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.work)
            implementation(libs.androidx.core)
            implementation(libs.androidx.biometric)
            implementation(libs.androidx.fragment)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.zxing.core)
            implementation(libs.camerax.camera2)
            implementation(libs.camerax.lifecycle)
            implementation(libs.camerax.view)
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
            }
        }
    }
}

// Every screen string lives in `composeResources/values*/strings.xml`. The
// generated accessor is made public and given a stable package, so a string is
// referred to as `Res.string.x` from any source set rather than through the
// module-derived package the plugin would otherwise invent.
compose.resources {
    publicResClass = true
    packageOfResClass = "dev.ocrm.app.resources"
    generateResClass = always
}

android {
    namespace = "dev.ocrm.app"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.ocrm.app"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        debug {
            // Lets a debug build talk to a local test server over plain http.
            // The platform has to agree as well, or the request never leaves
            // the phone: `src/debug/AndroidManifest.xml` is the other half.
            buildConfigField("boolean", "ALLOW_HTTP", "true")
        }
        release {
            buildConfigField("boolean", "ALLOW_HTTP", "false")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

compose.desktop {
    application {
        mainClass = "dev.ocrm.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "ocrm"
            // Native installers (dmg/msi) require MAJOR > 0. The app version is
            // android.defaultConfig.versionName; the desktop target is for development.
            packageVersion = "1.0.0"
        }
    }
}
