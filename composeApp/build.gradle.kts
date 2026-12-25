import java.util.Properties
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
        /**
         * There was no test source set here at all, which is what #69 was
         * about: half the Kotlin in the repository was reached by nothing but
         * `compileKotlinDesktop` and `assembleDebug`, and those only prove it
         * compiles. Most of this module is composables and will stay untested
         * on purpose, but the rules mixed in among them now have somewhere to
         * be tested from.
         */
        commonTest.dependencies {
            implementation(kotlin("test"))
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
    packageOfResClass = "club.cloudless.allo.app.resources"
    generateResClass = always
}

/** The short hash of the commit being built, or `dev` outside a git checkout. */
fun debugBuildId(): String = runCatching {
    providers.exec {
        commandLine("git", "rev-parse", "--short", "HEAD")
        workingDir = rootDir
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.matches(Regex("[0-9a-f]{4,40}")) } ?: "dev"

android {
    namespace = "club.cloudless.allo.app"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    // The release key lives outside the repository: `keystore.properties` at the
    // root (ignored by git) points at it. Without that file a release build is
    // left unsigned, which is what CI and anybody else's clone get.
    val keystore = rootProject.file("keystore.properties")
    if (keystore.exists()) {
        val props = Properties().apply { keystore.inputStream().use { load(it) } }
        signingConfigs {
            create("release") {
                storeFile = file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "club.cloudless.allo"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 4
        versionName = "0.3.1"
    }
    buildTypes {
        debug {
            // Says which commit a debug build was made from (#332): two debug
            // builds of 0.1.0 are otherwise indistinguishable on a phone. A
            // release keeps the clean version the update check compares with.
            versionNameSuffix = "-" + debugBuildId()
            // Lets a debug build talk to a local test server over plain http.
            // The platform has to agree as well, or the request never leaves
            // the phone: `src/debug/AndroidManifest.xml` is the other half.
            buildConfigField("boolean", "ALLOW_HTTP", "true")
        }
        release {
            buildConfigField("boolean", "ALLOW_HTTP", "false")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    // Where the APK is going to be installed from (#341). The two differ in
    // one thing: whether the app can fetch and install its own updates.
    //
    // `github` is what is attached to GitHub Releases, and it carries the
    // updater from #333, because nothing else will tell somebody who
    // installed it by hand that a new version exists.
    //
    // `fdroid` is what F-Droid builds, and it has no updater at all: no
    // REQUEST_INSTALL_PACKAGES, no provider, no request to api.github.com.
    // F-Droid's inclusion policy only allows an app to download executables
    // after an opt-in that says it bypasses F-Droid's checks, and F-Droid
    // signs what it builds with its own key, so a GitHub APK offered to an
    // F-Droid install would be refused by Android anyway. The store is the
    // updater there. Same applicationId, so the listing is the app's own.
    //
    // The difference lives in source sets rather than in a flag: the
    // `androidGithub` manifest and Kotlin are simply not in the other
    // build, which is something `aapt2 dump` and the dex can prove.
    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            isDefault = true
        }
        create("fdroid") {
            dimension = "distribution"
        }
    }
    // Kotlin finds a flavour's code in `src/androidGithub/kotlin`, while AGP
    // looks for its manifest and resources in `src/github`. Measured: with
    // the manifest under `androidGithub` and no mapping, the GitHub APK came
    // out without the permission or the provider. One folder per flavour.
    for (flavor in listOf("github", "fdroid")) {
        sourceSets.getByName(flavor) {
            val dir = "src/android" + flavor.replaceFirstChar { it.uppercase() }
            manifest.srcFile("$dir/AndroidManifest.xml")
            res.srcDir("$dir/res")
        }
    }
    // AGP otherwise writes the dependency list into the APK signing block,
    // encrypted with a key only Google Play can read. fdroidserver's scanner
    // counts that block (0x504B4453, "Dependency metadata") as a problem, and
    // nothing outside Play ever reads it (#341).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

compose.desktop {
    application {
        mainClass = "club.cloudless.allo.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "Allo"
            // Native installers (dmg/msi) require MAJOR > 0. The app version is
            // android.defaultConfig.versionName; the desktop target is for development.
            packageVersion = "1.0.0"
        }
    }
}

// The window background Android paints before Compose runs has to be a
// resource, so the surface colour exists twice: once in core/Palette.kt, where
// a test can check it reads, and once in res/values*/colors.xml. Two copies of
// a number drift. This fails the build when they do.
//
// The home-screen widget (#335) is drawn by the launcher, not by Compose, so
// its text colours are resources as well and are held to Palette.kt the same
// way: resource name to the field of the scheme it copies.
val checkSurfaceColors by tasks.registering {
    val palette = rootProject.file("shared/src/commonMain/kotlin/club/cloudless/allo/core/Palette.kt")
    val resources = mapOf(
        "light" to file("src/androidMain/res/values/colors.xml"),
        "dark" to file("src/androidMain/res/values-night/colors.xml"),
    )
    val copies = mapOf(
        "surface" to "surface",
        "widget_text" to "onSurface",
        "widget_text_variant" to "onSurfaceVariant",
        "widget_late" to "tertiary",
    )
    inputs.file(palette)
    inputs.files(resources.values)
    outputs.upToDateWhen { false }
    doLast {
        val text = palette.readText()
        for ((scheme, xml) in resources) {
            // `val light = Scheme(` ... `surface = 0xFFFAFBFF,`
            val block = Regex("""val $scheme = Scheme\(([^)]*)\)""", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)
                ?: error("no $scheme scheme in ${palette.name}")
            for ((name, field) in copies) {
                val kotlin = Regex("""\b$field\s*=\s*0x(\w{8})""").find(block)?.groupValues?.get(1)?.lowercase()
                    ?: error("no $field in the $scheme scheme")
                val res = Regex("""name="$name">#(\w+)<""").find(xml.readText())?.groupValues?.get(1)?.lowercase()
                    ?: error("no $name colour in ${xml.path}")
                // The alpha taken off by length, not as a leading "ff": the
                // dark tertiary is #FFB871, whose red is ff as well, and
                // removePrefix("ff") read it as b871.
                val expected = kotlin.takeLast(6)
                if (res.takeLast(6) != expected || (res.length == 8 && !res.startsWith("ff"))) {
                    error("$scheme $name is #$res in ${xml.name} and #$expected ($field) in Palette.kt - they are the same colour or neither is")
                }
            }
        }
    }
}

tasks.named("check") { dependsOn(checkSurfaceColors) }
