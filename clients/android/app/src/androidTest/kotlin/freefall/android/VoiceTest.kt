package freefall.android

import android.graphics.Rect
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Log
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.android.Device.FIXTURE
import freefall.android.Device.shell
import freefall.android.Device.waitFor
import freefall.core.AxNode
import freefall.core.Heard
import freefall.core.Hooks
import freefall.core.Mode
import freefall.core.Recogniser
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Phase 8 on the emulator: hold to talk with a fake recogniser, spoken replies with a fake speaker. No real audio. */
@RunWith(AndroidJUnit4::class)
class VoiceTest {
    private lateinit var s: FreefallService
    private val ov get() = s.overlay!!
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var realMic: () -> Boolean
    private lateinit var realCall: () -> Boolean

    companion object {
        @JvmStatic @AfterClass fun restore() = Device.restoreSettings()
    }

    /** The test's recogniser: hears `lines`, one per listen, when let go (or after `endMs` without a hold, as the end of speech). */
    private class Ear(vararg lines: String, val on: Boolean = true, val endMs: Long = 1_000) : Recogniser {
        private val left = ArrayDeque(lines.toList())
        val opened = AtomicInteger()
        val open = AtomicBoolean()
        val cancelled = AtomicBoolean()
        override fun available() = on
        override suspend fun listen(enough: Deferred<Unit>): String {
            opened.incrementAndGet(); open.set(true)
            try {
                withTimeoutOrNull(endMs) { enough.await() }
                return left.removeFirstOrNull().orEmpty()
            } catch (e: CancellationException) {
                cancelled.set(true); throw e
            } finally {
                open.set(false)
            }
        }
    }

    /** The test's speaker: keeps what it was given. */
    private class Mouth : Speaker {
        val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val silenced = AtomicInteger()
        /** Phase 12: speaking now, as far as the listening loop can tell. */
        @Volatile var speaking = false
        override fun speak(text: String) { said += text }
        override fun silence() { silenced.incrementAndGet() }
        override fun close() {}
        override fun lastSpoke() = if (speaking) android.os.SystemClock.elapsedRealtime() else 0L
    }

    private val mouth = Mouth()

    @Before fun setUp() {
        s = Device.service()
        Device.clearAppData(ctx)
        shell("pm grant freefall.android android.permission.RECORD_AUDIO")
        Device.onMain { ov.showBubble(true) }
        runBlocking { ov.claimStop() }?.invoke() // an earlier test's Stop is not this test's
        realMic = ov.micAllowed
        realCall = ov.callOn
        s.lastTask = null
        runBlocking { s.forget() } // an earlier test's messages are not this test's
        Device.onMain { ov.speaker = mouth }
        s.hooks = Yes()
    }

    @After fun tearDown() {
        // A test that failed can leave the recogniser open, and the next test's listen() would then be
        // refused for that alone (seen: a broken rule-11 check passed the locked test this way).
        try {
            listeningOff()
            Device.onMain { ov.stopNow() }
            waitFor("listening closed", 5_000) { main { !ov.hearing }.takeIf { it } }
        } finally {
            runBlocking { ov.claimStop() }?.invoke() // the Stop above is not the next test's
            runBlocking { s.shutdown() }
            s.brainConfig = "{}"
            s.hooks = ov
            Device.onMain { ov.recogniser = AndroidRecogniser(s); ov.speaker = null; ov.micAllowed = realMic; ov.callOn = realCall; ov.tryWords = null }
            runBlocking { s.forget() }
            Device.clearAppData(ctx)
            Device.home()
        }
    }

    // ---- helpers --------------------------------------------------------------------------

    private fun <T> main(get: () -> T): T { var v: Any? = null; Device.onMain { v = get() }; @Suppress("UNCHECKED_CAST") return v as T }
    private fun onScreen(v: View): Rect = main { IntArray(2).also(v::getLocationOnScreen).let { Rect(it[0], it[1], it[0] + v.width, it[1] + v.height) } }
    private fun tap(v: View) = onScreen(v).let { shell("input tap ${it.centerX()} ${it.centerY()}") }
    private fun up(v: View) = main { v.isAttachedToWindow && v.isShown && v.width > 0 }
    private fun stopShown() = main { ov.bubble.stop.visibility == View.VISIBLE && ov.bubble.stop.isAttachedToWindow }
    private fun default(): Target = Device.start(FIXTURE).let { Device.waitFixtureInFront(s) }
    private fun AxNode.says(text: String) = listOf(title, label, value).any { it?.contains(text) == true }
    private fun query(t: Target) = waitFor("the query field", 10_000) { Device.treeOf(s, t).firstOrNull { it.role == "field" && it.placeholder == "Search" } }
    private fun title() = main { ov.bubble.title.text.toString() }
    private fun caption() = main { ov.caption }

    private fun ear(e: Ear) = e.also { Device.onMain { ov.recogniser = it } }

    /** Phase 12: Keep listening on (the yes given) with the fake `e`, set before the switch goes on. */
    private fun keepListening(e: Ear): Ear {
        ear(e)
        Settings(ctx).listenAccepted = true
        Settings(ctx).alwaysListen = true
        ov.keepListening()
        return e
    }

    /** Phase 12: the stored switch off, and the loop's microphone closed. */
    private fun listeningOff() {
        Settings(ctx).alwaysListen = false
        ov.keepListening()
        waitFor("the loop's microphone closed", 5_000) { (!main { ov.loopOpen }).takeIf { it } }
    }

    /** The loop has opened `n` sessions (each earlier one's sentence handled: the loop is one session after the other). */
    private fun sessions(e: Ear, n: Int, ms: Long = 15_000) = waitFor("$n sessions", ms) { e.opened.get().takeIf { it >= n } }

    /** No new session for `ms`. */
    private fun noSession(e: Ear, why: String, ms: Long = 3_000) {
        val n = e.opened.get()
        Thread.sleep(ms)
        assertEquals("a session opened $why", n, e.opened.get())
        assertFalse("the microphone is open $why", e.open.get())
    }

    /** Files under the app's whole data directory that hold `text` (as AppShellTest's rule 14 test). */
    private fun filesHolding(text: String): List<String> {
        val needle = text.toByteArray()
        return java.io.File(ctx.applicationInfo.dataDir).walkTopDown().filter { it.isFile && it.canRead() }
            .filter { f -> runCatching { String(f.readBytes(), Charsets.ISO_8859_1).contains(String(needle, Charsets.ISO_8859_1)) }.getOrDefault(false) }
            .map { it.path }.toList()
    }

    private fun inLogcat(text: String) = shell("logcat -d").contains(text)

    /** A real touch held still on the bubble for `ms`, through the input system. */
    private fun hold(ms: Long) {
        waitFor("the bubble", 5_000) { up(ov.bubble.info).takeIf { it } }
        Thread.sleep(300) // measured: a touch on a bubble shown a moment ago can miss
        val r = onScreen(ov.bubble.info)
        shell("input swipe ${r.centerX()} ${r.centerY()} ${r.centerX()} ${r.centerY()} $ms")
    }

    /** The overlay's hooks with consent yes, every label kept. */
    private inner class Yes : Hooks by ov {
        val labels: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun label(label: String, detail: String?) { ov.label(label, detail); labels += label }
        override fun task(update: freefall.core.TaskUpdated) { ov.task(update); labels += "task:${update.state}" }
        val asked = AtomicInteger()
        override suspend fun consent(all: List<String>, new: List<String>): Boolean { asked.incrementAndGet(); return true }
    }

    private fun withScope(block: (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(scope) } finally { scope.cancel() }
    }

    private fun brainConfig(provider: String) = JSONObject()
        .put("provider", provider).put("decider", "fake")
        .put("data_dir", ctx.cacheDir.resolve("brain-test").path).toString()

    private fun scripted(script: String, block: () -> Unit) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(ctx))
        val file = ctx.cacheDir.resolve("fake-script.txt").apply { writeText(script) }
        val env = Python.getInstance().getModule("os")["environ"]!!
        env.callAttr("__setitem__", "FREEFALL_FAKE_SCRIPT_FILE", file.path)
        try {
            s.brainConfig = brainConfig("fake:script")
            block()
        } finally {
            env.callAttr("pop", "FREEFALL_FAKE_SCRIPT_FILE", null)
            file.delete()
        }
    }

    private fun awake() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        waitFor("screen on and unlocked", 10_000) { s.screenUsable().takeIf { it } }
    }

    // ---- hold to talk ---------------------------------------------------------------------

    /** A real held touch opens the recogniser; the bubble says Listening only while it is open, then what was heard. A tap still opens the box. */
    @Test fun aHeldTouchListensAndATapOpensTheBox() {
        val e = ear(Ear(""))
        val held = thread { hold(2_500) }
        waitFor("the recogniser open", 5_000) { e.open.get().takeIf { it } }
        assertEquals("Listening", title())
        assertNull("the box opened on a hold", main { ov.box })
        held.join()
        waitFor("the recogniser closed", 5_000) { (!e.open.get()).takeIf { it } }
        waitFor("Listening gone", 5_000) { title().takeIf { it != "Listening" } }
        assertEquals(1, e.opened.get())
        assertEquals(Overlay.NOTHING_HEARD, waitFor("the caption", 5_000) { caption() })
        assertNull("a hold opened the box", main { ov.box })
        // A short tap is still a click: the box, and no listening.
        tap(ov.bubble.info)
        waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        assertEquals(1, e.opened.get())
        // The bubble says that holding talks.
        assertTrue(main { ov.bubble.info.contentDescription.toString() }.contains("hold to talk"))
    }

    /** The hold is never sooner than the user's own touch-and-hold delay (Android's accessibility settings): with 1.5 s set, a 1 s touch is still a click. */
    @Test fun aHoldWaitsForTheUsersTouchAndHoldDelay() {
        val e = ear(Ear(""))
        val was = shell("settings get secure long_press_timeout").trim()
        try {
            shell("settings put secure long_press_timeout 1500")
            waitFor("the delay in this process", 10_000) { (ViewConfiguration.getLongPressTimeout() == 1500).takeIf { it } }
            hold(1_000)
            waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
            assertEquals("a touch shorter than the user's delay listened", 0, e.opened.get())
        } finally {
            shell(if (was == "null" || was.isEmpty()) "settings delete secure long_press_timeout" else "settings put secure long_press_timeout $was")
            waitFor("the delay put back", 10_000) { (ViewConfiguration.getLongPressTimeout() != 1500).takeIf { it } }
        }
    }

    /** The long-click action listens too, until the end of speech (the fake's 1 s here). */
    @Test fun theLongClickActionListensUntilTheEndOfSpeech() {
        val e = ear(Ear("", endMs = 1_000))
        assertTrue(main { ov.bubble.info.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null) })
        waitFor("the recogniser open", 5_000) { e.opened.get().takeIf { it == 1 } }
        waitFor("the end of speech", 5_000) { (!e.open.get() && title() != "Listening").takeIf { it } }
        assertFalse(e.cancelled.get())
    }

    /** No on-device recogniser: voice is off and the bubble says so; nothing listens. */
    @Test fun noRecogniserMeansVoiceIsOff() {
        val e = ear(Ear("search for Jev", on = false))
        hold(1_200)
        assertEquals(AndroidRecogniser.NO_RECOGNISER, waitFor("the caption", 5_000) { caption() })
        assertEquals(0, e.opened.get())
        assertNull("a refused hold opened the box", main { ov.box })
    }

    /** No microphone permission: nothing listens, and the bubble says where to allow it. */
    @Test fun noPermissionMeansNothingListens() {
        val e = ear(Ear("search for Jev"))
        Device.onMain { ov.micAllowed = { false } }
        hold(1_200)
        assertEquals(AndroidRecogniser.NO_MIC, waitFor("the caption", 5_000) { caption() })
        assertTrue(AndroidRecogniser.NO_MIC.contains("under Voice"))
        assertEquals(0, e.opened.get())
    }

    // ---- where the text goes --------------------------------------------------------------

    /** Spoken text starts a task with the stored default, here Background, and the embedded brain runs it to the end. */
    @Test fun aSpokenTaskRunsWithTheEmbeddedBrain() = scripted("type #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        val t = default()
        Settings(ctx).mode = Mode.Background
        ear(Ear("search for Jev"))
        hold(1_000)
        waitFor("Results for Jev", 30_000) { Device.treeOf(s, t).any { it.says("Results for Jev") }.takeIf { it } }
        Unit
    }

    /**
     * A spoken "stop" while a scripted task runs stops it: phase 12 makes it the client's own Stop (the route's
     * table), with no text to the busy brain. No new task starts, and no later command acts.
     */
    @Test fun aSpokenStopStopsTheRunningTask() = scripted("wait 4000\ntype #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        val t = default()
        Settings(ctx).mode = Mode.Background
        val seen = s.hooks as Yes
        val e = ear(Ear("search for Jev", "stop"))
        hold(1_000)
        waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
        // The defaults change meanwhile: the text still goes to the running task.
        Settings(ctx).mode = Mode.DryRun
        hold(1_000)
        waitFor("Paused", 10_000) { seen.labels.takeIf { "Paused" in it } }
        assertEquals(2, e.opened.get())
        assertEquals("the spoken stop started a new task instead of going to the running one", 1, seen.asked.get())
        Thread.sleep(5_000)
        assertNull("a command acted after a spoken stop", query(t).value)
    }

    // ---- the rules ------------------------------------------------------------------------

    /** Rule 1: a spoken task uses the stored default, which starts as Dry-run: its first step is drawn, nothing acts. */
    @Test fun rule1_aSpokenTaskUsesTheStoredDefaultDryRun() {
        val t = default()
        assertEquals(Mode.DryRun, Settings(ctx).mode)
        s.brainConfig = brainConfig("fake:demo")
        val e = ear(Ear("search for Jev"))
        hold(1_000)
        waitFor("a Dry-run mark", 30_000) { main { ov.marks() }.firstOrNull { it.label?.startsWith("Dry-run") == true } }
        assertEquals(1, e.opened.get())
        assertNull("the box opened: the task was not the spoken one", main { ov.box })
        assertNull("Dry-run acted", query(t).value)
    }

    /**
     * Rule 1, phase 10: Dry-run and Whole phone until the user picks; the bubble names the mode a spoken
     * task will use; a pick in the box is remembered; fresh settings start over at Dry-run.
     */
    @Test fun rule1_dryRunUntilTheUserPicksAndThePickIsRemembered() {
        default()
        assertEquals(Mode.DryRun, Settings(ctx).mode)
        assertFalse(Settings(ctx).thisApp)
        // The overlay outlives a test: an earlier one can leave it Thinking. The brain's idle label makes it idle.
        Device.onMain { ov.showBubble(true); ov.label("Listening", null) }
        assertEquals("Spoken tasks: Dry-run", waitFor("the mode in the bubble", 5_000) { main { ov.bubble.step.text.toString().takeIf { it.isNotEmpty() } } })
        assertNull("the hint is not a step", main { ov.step })
        s.brainConfig = brainConfig("fake:demo")
        pick(Mode.Guide, thisApp = false)
        assertEquals(Mode.Guide, Settings(ctx).mode)
        Device.clearAppData(ctx)
        assertEquals(Mode.DryRun, Settings(ctx).mode)
        assertFalse(Settings(ctx).thisApp)
    }

    /** Picks a mode and scope in the box and presses Go with a task. */
    private fun pick(mode: Mode, thisApp: Boolean, task: String = "search for Jev") {
        Device.onMain { ov.openBox() }
        // With the focus: a new window shows some 100 ms after its first draw, and a tap before that goes to the app under it.
        val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { main { it.root.hasWindowFocus() } } }
        Device.onMain {
            box.modes.getValue(mode).isChecked = true
            (if (thisApp) box.thisApp else box.whole).isChecked = true
            box.text.setText(task)
        }
        tap(box.go)
        waitFor("the box closed", 5_000) { (main { ov.box } == null).takeIf { it } }
    }

    /**
     * Drive picked in the box and Go: it is stored, the box reopens on it, and a spoken task runs in Drive. The
     * brain refuses a scripted model in Drive (`Session.scripted_ok`, a safety check kept as it is), so the task
     * shows it was given in Drive by the record's head and by that refusal (a Dry-run task would have started).
     */
    @Test fun aPickedModeIsRememberedForTheBoxAndForSpokenTasks() {
        default()
        s.brainConfig = brainConfig("fake:demo")
        Settings(ctx).driveConsent = true; s.driveConsent = true
        try {
            s.lastTask = null
            pick(Mode.Drive, thisApp = true)
            assertEquals(Mode.Drive, Settings(ctx).mode)
            assertTrue(Settings(ctx).thisApp)
            ranInDrive("search for Jev")
            // The box reopens on the pick (once the task's Stop is gone: the box never covers it).
            waitFor("Stop gone", 10_000) { (!stopShown()).takeIf { it } }
            Device.onMain { ov.openBox() }
            val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
            assertTrue(main { box.modes.getValue(Mode.Drive).isChecked && box.thisApp.isChecked })
            Device.onMain { ov.closeBox() }
            // A spoken task: Drive too.
            default()
            s.lastTask = null
            ear(Ear("search for Jev"))
            hold(1_000)
            // The brain's spoken path words the same refusal as its own (`Session.listen`).
            ranInDrive("search for Jev", "Ended: error audio: Speech recognized. Task did not start.")
        } finally {
            s.driveConsent = false
        }
    }

    /** The last task record shows `task` given in Drive and This app, and the brain refusing its scripted model there. */
    private fun ranInDrive(task: String, ending: String = "Ended: error dry_run_only") {
        val rec = waitFor("the task over", 30_000) { s.lastTask?.text()?.takeIf { "Ended:" in it } }
        Log.i("VoiceTest", "verify: a remembered Drive task: ${rec.lines().first()}; ${rec.lines().last()}")
        assertTrue(rec, rec.startsWith("${Device.APP}, drive, This app\nRequest: $task\n") && ending in rec)
    }

    /** Rule 3: a spoken task asks the same consent question before any frame; a no sends nothing. */
    @Test fun rule3_aSpokenTaskAsksBeforeAnyFrame() {
        default()
        s.hooks = s.asking(ov)
        s.consentStore = Settings(ctx).consent
        try {
            s.brainConfig = brainConfig("fake:demo")
            val shots = s.screenshots.get()
            val e = ear(Ear("search for Jev"))
            hold(1_000)
            val q = waitFor("the question", 15_000) { main { ov.question }?.takeIf { up(it.root) && main { it.cancel.height > 0 } } }
            assertEquals(1, e.opened.get())
            Thread.sleep(1_000)
            assertEquals("screenshots before an answer", shots, s.screenshots.get())
            Thread.sleep(Tuning.CONFIRM_SETTLE_MS)
            tap(q.cancel)
            waitFor("the question closed", 5_000) { (main { ov.question } == null).takeIf { it } }
            Thread.sleep(2_000)
            assertEquals("screenshots after a no", shots, s.screenshots.get())
            assertNull(Settings(ctx).consent.accepted())
        } finally {
            s.consentStore = Device.Forgetful
        }
    }

    /** Rule 5: listening opens no window; the bubble stays this app's own: not in the tree, black in frames, cut out of the touch scope. */
    @Test fun rule5_listeningOpensNoWindowAndTheBubbleStaysOwn() {
        default()
        fun ours() = s.windows.count { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        waitFor("the bubble", 5_000) { up(ov.bubble.root).takeIf { it } }
        Thread.sleep(500)
        val before = ours()
        val e = ear(Ear("", endMs = 30_000))
        assertTrue(main { ov.listen(held = false) })
        waitFor("listening", 5_000) { (e.open.get() && title() == "Listening").takeIf { it } }
        Thread.sleep(500)
        assertEquals("a new window while listening", before, ours())
        val r = onScreen(ov.bubble.root)
        assertTrue("own rects ${s.ownRects} miss the bubble $r", s.ownRects.any { it.contains(r) })
        val sc = Screen(s, null)
        val frame = Device.grabFrame(sc)
        assertTrue("the bubble shows in a frame", Device.picture(frame).allBlack(r))
        val tree = runBlocking { sc.tree() }.flatMap(Device::flatten)
        assertFalse("the bubble is in the tree", tree.any { it.says("Listening") || it.says("Freefall") })
        Device.onMain { ov.stopNow() }
        waitFor("closed", 5_000) { e.cancelled.get().takeIf { it } }
    }

    /** Rules 6 and 3: speech answers no question. A hold while the pill, the consent question or the task box is up opens nothing. */
    @Test fun rule6_rule3_speechAnswersNoQuestion() = withScope { scope ->
        default()
        val e = ear(Ear("yes", "yes", "yes"))
        // The pill.
        val pill = scope.async { ov.confirm("Press Search", 30.0) }
        val p = waitFor("the pill", 10_000) { main { ov.pill }?.takeIf { up(it.root) } }
        hold(1_000)
        assertFalse(main { ov.listen(held = false) })
        assertEquals(0, e.opened.get())
        assertFalse("the pill was answered", pill.isCompleted)
        tap(p.cancel)
        assertFalse(runBlocking { withTimeout(5_000) { pill.await() } })
        // The consent question.
        val asked = scope.async { ov.askConsent(listOf("OpenRouter"), listOf("OpenRouter")) }
        val q = waitFor("the question", 10_000) { main { ov.question }?.takeIf { up(it.root) } }
        assertFalse(main { ov.listen(held = false) })
        assertEquals(0, e.opened.get())
        assertFalse("the question was answered", asked.isCompleted)
        Thread.sleep(Tuning.CONFIRM_SETTLE_MS)
        tap(q.cancel)
        assertFalse(runBlocking { withTimeout(5_000) { asked.await() } })
        // The task box.
        Device.onMain { ov.openBox() }
        waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        assertFalse(main { ov.listen(held = false) })
        assertEquals(0, e.opened.get())
    }

    /** Rule 7: Stop stays shown during a hold; Stop during listening closes the recogniser, and what it held goes nowhere. */
    @Test fun rule7_stopDuringListeningCancelsTheRecogniser() {
        default()
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            val e = ear(Ear("search for Jev", "search for Jev"))
            val held = thread { hold(2_000) }
            waitFor("the recogniser open", 5_000) { e.open.get().takeIf { it } }
            val stop = onScreen(ov.bubble.stop)
            assertTrue("Stop went during a hold", stopShown())
            assertTrue("Stop $stop is not own", s.ownRects.any { it.contains(stop) })
            held.join()
            waitFor("closed", 5_000) { (!e.open.get()).takeIf { it } }
            // The long-click action's listening, then a real tap on Stop.
            val e2 = ear(Ear("search for Jev", endMs = 30_000))
            assertTrue(main { ov.listen(held = false) })
            waitFor("the recogniser open", 5_000) { e2.open.get().takeIf { it } }
            tap(ov.bubble.stop)
            waitFor("the recogniser cancelled", 5_000) { e2.cancelled.get().takeIf { it } }
            waitFor("Listening gone", 5_000) { title().takeIf { it != "Listening" } }
            Thread.sleep(1_000)
            assertNull("the cancelled words were used", main { ov.question })
            assertFalse("the cancelled words were shown", caption() == "search for Jev")
        } finally {
            release()
        }
    }

    /** Rule 11: no listening while the screen is off, and listening under way ends when it goes off. */
    @Test fun rule11_noListeningWithTheScreenOff() {
        default()
        val power = s.getSystemService(PowerManager::class.java)
        val e = ear(Ear("", endMs = 30_000))
        try {
            assertTrue(main { ov.listen(held = false) })
            waitFor("the recogniser open", 5_000) { e.open.get().takeIf { it } }
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!power.isInteractive).takeIf { it } }
            waitFor("the recogniser cancelled", 5_000) { e.cancelled.get().takeIf { it } }
            assertFalse("listening with the screen off", main { ov.listen(held = false) })
            assertEquals(1, e.opened.get())
        } finally {
            awake()
        }
    }

    /** Rule 11, the other half: the screen is on and the lock screen shows. The emulator's lock screen is off: on for this test only. */
    @Test fun rule11_noListeningWhileLocked() {
        default()
        val power = s.getSystemService(PowerManager::class.java)
        val e = ear(Ear("", endMs = 30_000))
        try {
            shell("locksettings set-disabled false")
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!power.isInteractive).takeIf { it } }
            shell("input keyevent KEYCODE_WAKEUP")
            waitFor("screen on and locked", 10_000) { (power.isInteractive && s.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked).takeIf { it } }
            assertFalse("listening while locked", main { ov.listen(held = false) })
            assertEquals(0, e.opened.get())
        } finally {
            shell("locksettings set-disabled true")
            awake()
        }
    }

    // ---- keep listening (phase 12) -------------------------------------------------------

    /**
     * Rule 13 and the switch: the loop listens only with the switch on and its yes given, the screen on and
     * unlocked and the task box closed; it listens again after unlock, and not at all once the switch is off.
     */
    @Test fun rule13_theLoopListensOnlyWhileTheScreenIsOnUnlockedAndTheBoxClosed() {
        default()
        val power = s.getSystemService(PowerManager::class.java)
        val e = ear(Ear(endMs = 600))
        Settings(ctx).alwaysListen = true
        ov.keepListening()
        noSession(e, "without the yes")
        keepListening(e)
        sessions(e, 2)
        assertTrue(title(), title().endsWith("· listening"))
        // The box is for typing.
        Device.onMain { ov.openBox() }
        waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        noSession(e, "with the box open")
        Device.onMain { ov.closeBox() }
        sessions(e, e.opened.get() + 1)
        try {
            shell("locksettings set-disabled false")
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!power.isInteractive).takeIf { it } }
            noSession(e, "with the screen off")
            shell("input keyevent KEYCODE_WAKEUP")
            waitFor("screen on and locked", 10_000) { (power.isInteractive && s.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked).takeIf { it } }
            noSession(e, "while locked")
            val n = e.opened.get()
            shell("locksettings set-disabled true")
            awake()
            sessions(e, n + 1, 10_000)
        } finally {
            shell("locksettings set-disabled true")
            awake()
        }
        listeningOff()
        noSession(e, "with the switch off")
        assertFalse(title(), title().contains("listening"))
    }

    /**
     * Rule 13: a call (any audio mode but normal, through the hook) closes the loop's microphone at once; a hold is
     * refused; after it, listening again. A hold that is under way when the call comes is closed too.
     */
    @Test fun rule13_aCallClosesTheMicrophone() {
        default()
        val e = keepListening(Ear(endMs = 30_000))
        waitFor("the loop's microphone open", 5_000) { e.open.get().takeIf { it } }
        Device.onMain { ov.callOn = { true } }
        ov.modeChanged()
        waitFor("the session closed", 5_000) { e.cancelled.get().takeIf { it } }
        noSession(e, "during a call")
        assertFalse("a hold listened during a call", main { ov.listen(held = false) })
        Device.onMain { ov.callOn = { false } }
        ov.modeChanged()
        sessions(e, 2, 5_000)
        // A hold under way: its session is closed by the call, not left open until the finger lifts.
        listeningOff()
        val h = ear(Ear(endMs = 30_000))
        val held = thread { hold(4_000) }
        waitFor("Listening", 5_000) { title().takeIf { it == "Listening" } }
        Device.onMain { ov.callOn = { true } }
        ov.modeChanged()
        waitFor("the hold's session closed", 2_000) { h.cancelled.get().takeIf { it } }
        assertFalse(title(), title() == "Listening")
        held.join()
        Device.onMain { ov.callOn = { false } }
        ov.modeChanged()
    }

    /** Rule 13: with the confirmation pill up, "allow" and "yes" change nothing; the stop word answers it no. */
    @Test fun rule13_withThePillUpVoiceCanStopAndNeverApprove() = withScope { scope ->
        default()
        val pill = scope.async { ov.confirm("Press Search", 60.0) }
        waitFor("the pill", 10_000) { main { ov.pill }?.takeIf { up(it.root) } }
        val e = keepListening(Ear("allow", "yes", "stop", endMs = 600))
        sessions(e, 3)
        assertFalse("speech answered the pill", pill.isCompleted)
        assertFalse("the stop word did not answer no", runBlocking { withTimeout(5_000) { pill.await() } })
        assertNull("a task started", s.lastTask)
    }

    /** While Freefall speaks only a stop counts, and what it heard then is not kept as the sentence before. */
    @Test fun whileFreefallSpeaksOnlyTheStopWordActs() {
        default()
        val release = runBlocking { ov.claimStop() }!!
        try {
            mouth.speaking = true
            val n = mouth.silenced.get()
            val e = keepListening(Ear("freefall, open the clock", "open the clock", "stop", endMs = 600))
            sessions(e, 4)
            assertEquals("only the stop acted", n + 1, mouth.silenced.get())
            assertNull("a task started from what was heard while Freefall spoke", s.lastTask)
            assertFalse(caption() == "open the clock")
        } finally {
            release()
        }
        mouth.speaking = false
        Thread.sleep(Tuning.SPEAK_GUARD_MS)
        ear(Ear("freefall", endMs = 600))
        assertEquals(Overlay.SAY_WHAT, waitFor("the hint", 10_000) { caption()?.takeIf { it == Overlay.SAY_WHAT } })
        assertNull(s.lastTask)
    }

    /** A hold takes the microphone from the loop (its session closes first) and gives it back. */
    @Test fun aHoldWorksWithTheLoopOn() {
        default()
        val e = keepListening(Ear(endMs = 30_000))
        waitFor("the loop's microphone open", 5_000) { e.open.get().takeIf { it } }
        val held = thread { hold(1_500) }
        waitFor("Listening", 5_000) { title().takeIf { it == "Listening" } }
        assertTrue("the loop's session is still open", e.cancelled.get())
        assertEquals(2, e.opened.get())
        held.join()
        assertEquals(Overlay.NOTHING_HEARD, waitFor("the caption", 5_000) { caption() })
        sessions(e, 3, 5_000)
    }

    /** A lone work word: the sentence heard before it is the task (Dry-run here), and it is remembered. */
    @Test fun aLoneWorkWordGivesTheSentenceBefore() {
        default()
        s.brainConfig = brainConfig("fake:demo")
        keepListening(Ear("search for Jev", "Freefall!", endMs = 600))
        val rec = waitFor("the task", 30_000) { s.lastTask?.text() }
        assertTrue(rec, rec.startsWith("${Device.APP}, dry-run, Whole phone\nRequest: search for Jev\n"))
        waitFor("remembered", 30_000) { s.memory.all().takeIf { it == listOf("search for Jev") } }
    }

    /**
     * Rule 12: speech not said to Freefall (no word, the word in the middle or inside a longer word) starts
     * nothing, is not shown, and is in no file of the app and not in the system log.
     */
    @Test fun rule12_speechNotSaidToFreefallStartsNothingAndIsKeptNowhere() {
        default()
        val word = "quo" + (1..6).map { ('a'..'z').random() }.joinToString("")
        val e = keepListening(Ear("please open the $word list", "the $word thing freefall said", "freefallish $word", endMs = 600))
        sessions(e, 4)
        assertNull("a task started", s.lastTask)
        assertEquals(0, (s.hooks as Yes).asked.get())
        assertTrue(s.memory.all().isEmpty())
        val shown = main { listOf(ov.bubble.title.text, ov.bubble.step.text, ov.bubble.caption.text, ov.bubble.info.contentDescription).joinToString() }
        assertFalse("overheard speech is shown: $shown", word in shown)
        listeningOff()
        assertTrue("'$word' is in ${filesHolding(word)}", filesHolding(word).isEmpty())
        assertFalse("'$word' is in logcat", inLogcat(word))
    }

    /**
     * Phase 12, a steer by voice with the embedded brain: said while a task runs, it stops the task, waits for it
     * to end, then starts one task in the same mode and scope with both texts. Both are remembered.
     */
    @Test fun aSpokenSteerStopsTheTaskAndStartsOneWithBoth() = scripted("wait 4000\ntype #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        default()
        Settings(ctx).mode = Mode.Background
        val seen = s.hooks as Yes
        ear(Ear("search for Jev", "make it Jo instead"))
        hold(1_000)
        waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
        Settings(ctx).mode = Mode.DryRun // the steer keeps the running task's mode
        hold(1_000)
        val rec = waitFor("the steer's task", 30_000) { s.lastTask?.text()?.takeIf { "The user added" in it } }
        assertTrue(rec, rec.startsWith("${Device.APP}, background, This app\nRequest: search for Jev\nThe user added while this was running:\nmake it Jo instead\n"))
        assertTrue("no stop before the steer: ${seen.labels}", "Paused" in seen.labels)
        assertEquals(listOf("search for Jev", "make it Jo instead"), waitFor("remembered", 10_000) { s.memory.all().takeIf { it.size == 2 } })
    }

    /** A steer hands its task over only once the running one has stopped (the brain's Paused): the brain refuses text while it is busy. */
    @Test fun aSteerWaitsUntilTheTaskHasStopped() = scripted("wait 8000\n---\ndone \"found\"") {
        default()
        Settings(ctx).mode = Mode.Background
        val seen = s.hooks as Yes
        ear(Ear("search for Jev"))
        hold(1_000)
        waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
        val idle = { seen.labels.toList().count { it == "Paused" || it == "Listening" } } // a copy: labels still arrive
        val n = idle()
        val t0 = android.os.SystemClock.elapsedRealtime()
        assertNotNull("the steer gave up", runBlocking { s.steer("make it Jo instead") })
        assertTrue("steer() came back while the task still ran: ${seen.labels}", idle() > n)
        Log.i("VoiceTest", "verify: a steer's wait for the stopped task: ${android.os.SystemClock.elapsedRealtime() - t0} ms")
    }

    /**
     * "Try your words" (the app's own screen shows): what the loop hears is shown there and starts nothing.
     * Rule 7: a stop said then still stops (here it answers the pill no).
     */
    @Test fun rule7_tryYourWordsActsOnNothingButAStop() = withScope { scope ->
        default()
        val lines = Collections.synchronizedList(mutableListOf<String>())
        Device.onMain { ov.tryWords = { lines += it } }
        val e = keepListening(Ear("freefall, open the clock", endMs = 600))
        sessions(e, 2, 30_000)
        assertEquals(listOf(Overlay.tried("freefall, open the clock", Heard.Task("open the clock"))), lines.toList())
        assertNull("a task started from the try line", s.lastTask)
        val pill = scope.async { ov.confirm("Press Search", 60.0) }
        waitFor("the pill", 10_000) { main { ov.pill }?.takeIf { up(it.root) } }
        ear(Ear("stop", endMs = 600))
        assertEquals("the stop word did not answer no", false, runBlocking { withTimeoutOrNull(10_000) { pill.await() } })
        assertEquals(Overlay.tried("stop", Heard.Stop), lines.last())
        assertNull("a task started", s.lastTask)
    }

    /**
     * Idle, a stop phrase said to Freefall is no task: upstream's phrases through the real `is_stop` in the embedded
     * Python, by the loop and by a hold, and the user's stop word.
     */
    @Test fun idleAStopPhraseStartsNoTask() {
        default()
        s.brainConfig = brainConfig("fake:demo")
        val t0 = android.os.SystemClock.elapsedRealtime()
        val e = keepListening(Ear("freefall, cancel", "freefall never mind", "freefall, stop", endMs = 600))
        sessions(e, 2, 60_000) // the first sentence is handled: Python, if this is its first use, has started
        Log.i("VoiceTest", "verify: the first sentence said to Freefall was handled ${android.os.SystemClock.elapsedRealtime() - t0 - 600} ms after it was heard")
        sessions(e, 4, 30_000)
        listeningOff()
        ear(Ear("cancel"))
        hold(1_000)
        waitFor("the caption", 5_000) { caption()?.takeIf { it == "cancel" } }
        Thread.sleep(3_000) // a task would be on record by now: task() records it before anything else
        assertNull("a stop phrase became a task: ${s.lastTask?.text()}", s.lastTask)
        assertEquals(0, (s.hooks as Yes).asked.get())
        assertTrue(s.memory.all().toString(), s.memory.all().isEmpty())
    }

    // ---- spoken replies -------------------------------------------------------------------

    /** Off by default; on, each say line is spoken and shown; Stop silences it and nothing is spoken until the next task; a hold silences it too. */
    @Test fun spokenRepliesAreOffByDefaultAndStopSilencesThem() {
        assertFalse(Settings(ctx).speakReplies)
        ov.say("one")
        waitFor("the caption", 5_000) { caption()?.takeIf { it == "one" } }
        assertTrue("spoken while off: ${mouth.said}", mouth.said.isEmpty())
        Settings(ctx).speakReplies = true
        ov.say("two")
        waitFor("spoken", 5_000) { mouth.said.toList().takeIf { it == listOf("two") } }
        assertEquals("two", caption())
        val n = mouth.silenced.get()
        Device.onMain { ov.stopNow() }
        assertTrue("Stop did not silence", mouth.silenced.get() > n)
        ov.say("three")
        waitFor("the caption", 5_000) { caption()?.takeIf { it == "three" } }
        assertEquals("spoken after Stop", listOf("two"), mouth.said.toList())
        // A new task's claim: speaking again; a hold silences it.
        runBlocking { ov.claimStop() }?.invoke()
        ov.say("four")
        waitFor("spoken", 5_000) { mouth.said.toList().takeIf { it == listOf("two", "four") } }
        val m = mouth.silenced.get()
        ear(Ear(""))
        hold(1_000)
        assertTrue("a hold did not silence", mouth.silenced.get() > m)
    }

    /** Only an installed voice that needs no network, for the phone's language (rule 3). */
    @Test fun theVoiceChoiceRefusesANetworkVoice() {
        fun voice(name: String, locale: Locale, network: Boolean, features: Set<String> = emptySet()) =
            Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, network, features)
        val net = voice("net", Locale.US, network = true)
        val missing = voice("missing", Locale.US, network = false, features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        val french = voice("fr", Locale.FRANCE, network = false)
        val local = voice("local", Locale.UK, network = false)
        assertNull(offlineVoice(setOf(net), Locale.US))
        assertNull(offlineVoice(setOf(net, missing, french), Locale.US))
        assertNull(offlineVoice(null, Locale.US))
        assertEquals(local, offlineVoice(setOf(net, missing, french, local), Locale.US))
    }
}
