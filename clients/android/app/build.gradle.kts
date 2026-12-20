plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "freefall.android"
    compileSdk = 36
    // -PtestBuildType=release runs the instrumented tests against the build that ships
    testBuildType = providers.gradleProperty("testBuildType").getOrElse("debug")
    defaultConfig {
        applicationId = "freefall.android"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }
    buildTypes {
        release {
            isMinifyEnabled = false   // ponytail: no code shrinking. Add R8 with keep rules when APK size matters
            // ponytail: signed with this machine's debug key, so a build from another machine cannot update
            // this one in place. Create a real keystore before the APK goes to other people.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation("com.google.android.material:material:1.13.0")
}
