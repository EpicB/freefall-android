// Plain Kotlin/JVM: no android.* imports, so its tests run without an emulator.
plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(21) }
dependencies { testImplementation(kotlin("test")) }
tasks.test { useJUnitPlatform() }
