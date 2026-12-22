plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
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
        versionCode = 14
        versionName = "0.3"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = false   // ponytail: no code shrinking. Add R8 with keep rules when APK size matters
            // ponytail: signed with this machine's debug key, so a build from another machine cannot update
            // this one in place. Create a real keystore before the APK goes to other people.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    // am instrument --no-window-animation: frames settle sooner.
    testOptions { animationsDisabled = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// The brain's package, copied without __pycache__ and the editable install's egg-info,
// which a source directory pointed at ../../src would package too.
val syncBrain = tasks.register<Sync>("syncBrain") {
    from(rootDir.resolve("../../src/freefall")) { exclude("**/__pycache__/**", "**/*.pyc") }
    into(layout.buildDirectory.dir("brain/freefall"))
}

chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython(rootDir.resolve("../../.venv/bin/python").path)
        pip {
            // Only what the server path imports (websockets, httpx, PIL); upstream's pins.
            install("websockets==15.0.1")
            install("httpx==0.29.0")
            // httpx's dependencies, at upstream's pins too (pip would otherwise take the newest).
            install("anyio==4.16.0"); install("certifi==2026.11.20"); install("h11==0.16.0")
            install("httpcore==1.0.9"); install("idna==3.20"); install("typing-extensions==4.16.0")
            install("pillow==11.0.0")   // newest Android build on Chaquopy's index; upstream pins 13.0.0
        }
    }
    sourceSets { getByName("main") { srcDir(layout.buildDirectory.dir("brain")) } }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("PythonSources") }
    .configureEach { dependsOn(syncBrain) }

dependencies {
    implementation(project(":core"))
    implementation("com.google.android.material:material:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Ink.Draw carries the brain's JSON params (Overlay); the same version :core uses.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp:5.3.2")
}

// The device tests need both fixture apps (README, "Seeing"). AGP installs on ANDROID_SERIAL only.
tasks.matching { it.name.startsWith("connected") && it.name.endsWith("AndroidTest") }
    .configureEach { dependsOn(":fixture:installDebug", ":fixture:installCover") }
