package freefall.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive

/**
 * The real brain (clients/scripts/fake_brain.py, scripted fake model, no network) over a
 * loopback socket. Each test starts its own brain with a new token, HOME and data dir.
 */
class RealBrainTest {
    private class Brain(token: String, provider: String, script: String? = null) {
        val process: Process
        val port: Int

        init {
            val python = System.getenv("FREEFALL_PYTHON") ?: error("FREEFALL_PYTHON is set by Gradle")
            check(File(python).canExecute()) { "no Python at $python: make the repo venv first" }
            val home = Files.createTempDirectory("home").toFile()
            val dataDir = Files.createTempDirectory("data").toFile()
            val pb = ProcessBuilder(python, "clients/scripts/fake_brain.py", "--data-dir", dataDir.path, "--provider", provider)
                .directory(repo)
                .redirectError(Files.createTempFile("brain", ".log").toFile())
            pb.environment().clear()
            pb.environment() += mapOf("HOME" to home.path, "PATH" to "/usr/bin:/bin", "FREEFALL_OWNER_TOKEN" to token)
            if (script != null) {
                pb.environment()["FREEFALL_FAKE_SCRIPT_FILE"] = Files.createTempFile("script", ".txt").toFile().apply { writeText(script) }.path
            }
            process = pb.start()
            val first = process.inputStream.bufferedReader().readLine() ?: error("the brain exited before PORT")
            port = first.removePrefix("PORT ").trim().toInt()
        }

        fun end() {
            process.outputStream.close()
            if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
        }
    }

    private val brains = mutableListOf<Brain>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun end() {
        scope.cancel()
        brains.forEach { it.end() }
    }

    private fun token() = ByteArray(24).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

    private val jpeg = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(1080, 2400, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

    private class Run(val t: Recorded, val s: Session, val hooks: FakeHooks, val input: FakeInput, val ax: FakeAx)

    private fun connect(brainToken: String, sessionToken: String = brainToken, provider: String = "fake:demo", script: String? = null,
                        mode: Mode = Mode.DryRun, target: String? = null, nodes: List<AxNode> = emptyList()): Run {
        val b = Brain(brainToken, provider, script).also(brains::add)
        val t = Recorded(LoopbackTransport(b.port)).also { it.pump(scope) }
        val hooks = FakeHooks()
        val input = FakeInput()
        val ax = FakeAx(nodes)
        val capture = FakeCapture(Frame(jpeg, 1080, 2400, listOf(0.0, 0.0, 1080.0, 2400.0)))
        val s = Session(SessionConfig(sessionToken, 1080, 2400, mode, target), t, capture, ax, input, hooks, MemoryStore(), scope)
        return Run(t, s, hooks, input, ax)
    }

    /** Send a task and keep sending frames until the brain says it is done. */
    private suspend fun Run.task(text: String) {
        s.start(20_000)
        s.captureOnce()
        s.sendText(text)
        withTimeout(20_000) {
            while (hooks.tasks.none { it.state == "done" }) {
                s.captureOnce()
                delay(300)
            }
        }
    }

    @Test
    fun dryRunDemoPostsNothing() = runBlocking {
        val r = connect(token())
        r.task("show me a dry run")
        val results = r.t.results()
        assertTrue(results.size >= 4, "$results")
        assertTrue(results.all { it["ok"]!!.jsonPrimitive.content == "true" }, "$results ${r.hooks.log}")
        assertTrue(results.any { "tap 640 360" in it.toString() }, "$results")
        assertTrue(r.hooks.log.any { it.startsWith("say") && "dry run" in it }, "${r.hooks.log}")
        assertTrue(r.input.performed.isEmpty())
        assertEquals(0, r.t.closes.size)
    }

    @Test
    fun backgroundDemoActsOnlyOnTheTarget() = runBlocking {
        val r = connect(token(), mode = Mode.Background, target = "Fixture",
            nodes = listOf(AxNode("field", title = "Message", rect = listOf(540, 340, 200, 40))))
        r.task("type a hello")
        val results = r.t.results()
        assertTrue(results.all { it["ok"]!!.jsonPrimitive.content == "true" }, "$results ${r.hooks.log}")
        assertTrue(r.input.performed.isNotEmpty())
        assertTrue(r.input.performed.all { it.second == Mode.Background })
        assertTrue(r.hooks.log.none { it.startsWith("error") }, "${r.hooks.log}")
        assertTrue(r.t.of("ax.elements").isNotEmpty())
    }

    @Test
    fun scriptedElementLinesReachTheTree() = runBlocking {
        val script = "type #1 \"Jev\"\npress #2\n---\ndone \"ok\""
        val r = connect(token(), provider = "fake:script", script = script, mode = Mode.Background, target = "Fixture",
            nodes = listOf(
                AxNode("field", title = "Name", rect = listOf(100, 300, 400, 80)),
                AxNode("button", title = "Save", rect = listOf(100, 500, 200, 80)),
            ))
        r.task("fill in the name")
        assertEquals(listOf<Pair<AxAction, String?>>(AxAction.Insert to "Jev", AxAction.Press to null), r.ax.acts.toList(), "${r.t.results()} ${r.hooks.log}")
    }

    /**
     * Phase 8: what the recogniser heard goes to the brain as text with `spoken: true`, and a spoken
     * "stop" stops the running task: Paused, and no later command acts. No audio goes out.
     */
    @Test
    fun spokenTextReachesTheBrainAndASpokenStopStops() = runBlocking {
        val script = "wait 4000\ntype #1 \"Jev\"\npress #2\n---\ndone \"found\""
        val r = connect(token(), provider = "fake:script", script = script, mode = Mode.Background, target = "Fixture",
            nodes = listOf(
                AxNode("field", title = "Search", rect = listOf(100, 300, 400, 80)),
                AxNode("button", title = "Search", rect = listOf(100, 500, 200, 80)),
            ))
        val ear = FakeRecogniser("search for Jev", "stop")
        val letGo = kotlinx.coroutines.CompletableDeferred(Unit)
        r.s.start(20_000)
        r.s.captureOnce()
        r.s.sendText(ear.listen(letGo), spoken = true)
        withTimeout(20_000) { while ("label Working" !in r.hooks.log) { r.s.captureOnce(); delay(300) } }
        r.s.sendText(ear.listen(letGo), spoken = true)
        withTimeout(20_000) { while ("label Paused" !in r.hooks.log) delay(100) }
        // Past the script's wait: frames still go, and nothing acts.
        repeat(20) { r.s.captureOnce(); delay(300) }
        assertTrue(r.ax.acts.isEmpty() && r.input.performed.isEmpty(), "acted after a spoken stop: ${r.ax.acts} ${r.input.performed} ${r.hooks.log}")
        val sent = r.t.of("input.text.append").map { it["text"]!!.jsonPrimitive.content to it["spoken"]?.jsonPrimitive?.content }
        assertEquals(listOf("search for Jev" to "true", "stop" to "true"), sent)
        assertTrue(r.t.texts.map(::type).none { it.startsWith("input.audio") }, "${r.t.texts.map(::type)}")
        assertEquals(r.t.of("media.frame.meta").size, r.t.binaries.size, "a binary that is not a frame")
    }

    @Test
    fun rule8_aWrongTokenIsClosedByTheBrain() = runBlocking {
        val r = connect(token(), sessionToken = token())
        assertFailsWith<SessionRefused> { r.s.start(20_000) }
        withTimeout(20_000) { while (r.t.closes.isEmpty()) delay(50) }
        assertEquals(WS_POLICY_VIOLATION, r.t.closes.first())
        assertTrue(r.t.binaries.isEmpty())
        assertEquals(listOf("session.create"), r.t.texts.map(::type))
    }
}
