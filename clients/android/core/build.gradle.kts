plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin { jvmToolchain(21) }

dependencies {
    // One OkHttp version for the whole project: :app's androidTest pins the same.
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // Draft 2020-12 JSON Schema validator: tests only, never in the app.
    testImplementation("com.networknt:json-schema-validator:1.5.8")
}

// The real-brain tests start clients/scripts/fake_brain.py with the repo's venv.
val repoRoot = rootDir.resolve("../..").canonicalFile

tasks.test {
    useJUnitPlatform()
    inputs.dir(repoRoot.resolve("src/freefall")).withPropertyName("brain").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(repoRoot.resolve("protocol/freefall-protocol.v1.json")).withPropertyName("schema").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(repoRoot.resolve("clients/scripts/fake_brain.py")).withPropertyName("fakeBrain").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(repoRoot.resolve("clients/brain/lines/tests/fixtures/lines_cases.json")).withPropertyName("linesFixture").withPathSensitivity(PathSensitivity.RELATIVE)
    val tmp = layout.buildDirectory.dir("test-tmp").get().asFile
    doFirst { tmp.mkdirs() }
    systemProperty("java.io.tmpdir", tmp.path)
    environment("FREEFALL_PYTHON", repoRoot.resolve(".venv/bin/python").path)
    environment("FREEFALL_REPO", repoRoot.path)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
