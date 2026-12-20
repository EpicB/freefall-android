plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "freefall.fixture"
    compileSdk = 36
    defaultConfig {
        applicationId = "freefall.fixture"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        manifestPlaceholders["fixtureTheme"] = "@style/Theme.Material3.DayNight"
        resValue("string", "fixture_label", "Fixture")
    }
    buildTypes {
        // A second app from the same code (another package and uid): a small floating window in
        // another colour, shown over part of the fixture by the rule 10 tests.
        create("cover") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".cover"
            manifestPlaceholders["fixtureTheme"] = "@android:style/Theme.Material.Light.Dialog.NoActionBar"
            resValue("string", "fixture_label", "Cover")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("com.google.android.material:material:1.13.0")
}
