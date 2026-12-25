plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.sqldelight)
}

kotlin {
    androidTarget()
    jvm("desktop")
    jvmToolchain(17)

    // Both targets are a JVM, and what they share beyond the common code is
    // javax.crypto: one implementation of the backup's cipher rather than two
    // copies that could drift apart (#339).
    applyDefaultHierarchyTemplate {
        common {
            group("jvmShared") {
                withAndroidTarget()
                withJvm()
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            // Only the data layer uses it: core stays stdlib-only so that
            // tools/test-core-standalone.sh keeps compiling without Gradle.
            implementation(libs.kotlinx.datetime)
            implementation(libs.ktor.client.core)
            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.sqldelight.android)
        }
        val desktopMain by getting {
            dependencies {
                implementation(libs.ktor.client.cio)
                implementation(libs.sqldelight.jvm)
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(libs.sqldelight.jvm)
                // For LiveFileSyncTest, which talks to a real server when it
                // is given one and skips itself when it is not.
                implementation(libs.ktor.client.cio)
            }
        }
    }
}

android {
    namespace = "club.cloudless.allo.shared"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

sqldelight {
    databases {
        create("OcrmDatabase") {
            packageName.set("club.cloudless.allo.db")
            // One .db per shipped version, kept in the repository, so there is
            // a record of what each release actually put on a phone.
            schemaOutputDirectory.set(file("src/commonMain/sqldelight/databases"))
            // The point of all this. The CREATE statements in the .sq describe
            // what a fresh install gets; migrations/*.sqm describe what an
            // existing install is walked through. This fails the build when the
            // two stop agreeing, which is the mistake that cannot be caught by
            // testing - a fresh install is always fine, and only the phones
            // that already had the app break.
            //
            // Before this, migrate() was generated empty: adding a column would
            // have produced `no such column` on every installed copy, with
            // nothing in the build or in CI saying so.
            //
            // The first migration is 0.sqm on purpose, which keeps the derived
            // version at 1 - the same version already in the field. Numbering
            // it 1.sqm makes the schema version 2, and then every installed
            // copy tries to create tables it already has.
            verifyMigrations.set(true)
        }
    }
}

// Hooked onto `check` rather than left as a task somebody has to remember:
// a migration gate that only runs when invoked by hand is not a gate.
tasks.named("check") { dependsOn("verifySqlDelightMigration") }
