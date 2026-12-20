package freefall.android

import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.android.Device.FIXTURE
import freefall.android.Device.shell
import freefall.android.Device.waitFor
import freefall.core.AxNode
import freefall.core.ConsentStore
import freefall.core.Hooks
import freefall.core.Mapping
import freefall.core.Mode
import freefall.core.Session
import freefall.core.SessionConfig
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/** Phase 6 on the emulator: the bubble, Stop, the task box, the confirmation pill and the ink layer. */
@RunWith(AndroidJUnit4::class)
class OverlayTest {
    private lateinit var s: FreefallService
    private val ov get() = s.overlay!!
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    companion object {
        private const val TAG = "OverlayTest"
        @JvmStatic @AfterClass fun restore() = Device.restoreSettings()
    }

    @Before fun setUp() {
        s = Device.service()
        Device.onMain { ov.showBubble(true) }
        s.hooks = ov
    }

    @After fun tearDown() {
        runBlocking { s.shutdown() }
        s.brainConfig = "{}"
        s.hooks = ov
        Device.home()
    }

    // ---- helpers --------------------------------------------------------------------------

    private fun <T> main(get: () -> T): T { var v: Any? = null; Device.onMain { v = get() }; @Suppress("UNCHECKED_CAST") return v as T }
    private fun onScreen(v: View): Rect = main { IntArray(2).also(v::getLocationOnScreen).let { Rect(it[0], it[1], it[0] + v.width, it[1] + v.height) } }
    /** A real tap through the input system, at the view's middle. */
    private fun tap(v: View) = onScreen(v).let { shell("input tap ${it.centerX()} ${it.centerY()}") }
    private fun up(v: View) = main { v.isAttachedToWindow && v.isShown && v.width > 0 }
    /** The pill, once its window is in the window list: a tap on a window added a moment ago can be lost. */
    private fun pill() = waitFor("the pill", 10_000) {
        main { ov.pill }?.takeIf { p -> up(p.root) && onScreen(p.root).let { r -> s.windows.any { w -> Rect().also(w::getBoundsInScreen) == r } } }
    }
    private fun stopShown() = main { ov.bubble.stop.visibility == View.VISIBLE && ov.bubble.root.isAttachedToWindow }

    private fun default(): Target = Device.start(FIXTURE).let { Device.waitFixtureInFront(s) }
    private fun nodes(t: Target) = Device.treeOf(s, t)
    private fun AxNode.says(text: String) = listOf(title, label, value).any { it?.contains(text) == true }
    private fun query(t: Target) = waitFor("the query field", 10_000) { nodes(t).firstOrNull { it.role == "field" && it.placeholder == "Search" } }

    /** The overlay's hooks, with consent yes and every label kept. */
    private inner class Yes : Hooks by ov {
        val labels: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun label(label: String, detail: String?) { labels += label; ov.label(label, detail) }
        override suspend fun consent(all: List<String>, new: List<String>) = true
    }

    private object NoStore : ConsentStore {
        override fun accepted(): Set<String>? = null
        override fun remember(names: Set<String>) {}
    }

    /** A session with the fake brain and the overlay as its hooks, after its first frame. */
    private fun session(scope: CoroutineScope, brain: Brain, mode: Mode, t: Target?, hooks: Hooks = Yes()): Session {
        val sc = Screen(s, t)
        val session = Session(SessionConfig(brain.token, 1080, 2400, mode, t?.label), brain, sc, sc, Hands(s, t), hooks, NoStore, scope)
        runBlocking { session.start() }
        waitFor("a frame", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
        return session
    }

    private fun withScope(block: (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(scope) } finally { scope.cancel() }
    }

    private fun Brain.confirm(id: String, countdown: Double) = push("confirm.request", """{"confirm_id":"$id","summary":"Press Search","countdown_s":$countdown}""")
    private fun Brain.reply(id: String, ms: Long = 10_000) = waitFor("the reply to $id", ms) { of("confirm.reply").firstOrNull { it.getString("confirm_id") == id } }.getBoolean("approved")
    /** The last frame's mapping: a frame without a region is of the whole display (Screen.encode). */
    private fun Brain.mapping() = of("media.frame.meta").last().let { m ->
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val region = m.optJSONArray("region")?.let { r -> (0 until 4).map(r::getDouble) } ?: listOf(0.0, 0.0, d.width().toDouble(), d.height().toDouble())
        Mapping(region, m.getInt("width"), m.getInt("height"))
    }

    private fun brainConfig(provider: String) = JSONObject()
        .put("provider", provider).put("decider", "fake")
        .put("data_dir", ctx.cacheDir.resolve("brain-test").path).toString()

    /** The embedded brain with a script and, when given, the fake decider's answers. */
    private fun scripted(script: String, answers: String? = null, block: () -> Unit) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(ctx))
        val file = ctx.cacheDir.resolve("fake-script.txt").apply { writeText(script) }
        val env = Python.getInstance().getModule("os")["environ"]!!
        env.callAttr("__setitem__", "FREEFALL_FAKE_SCRIPT_FILE", file.path)
        if (answers != null) env.callAttr("__setitem__", "FREEFALL_FAKE_ANSWERS", answers)
        try {
            s.brainConfig = brainConfig("fake:script")
            block()
        } finally {
            env.callAttr("pop", "FREEFALL_FAKE_SCRIPT_FILE", null)
            env.callAttr("pop", "FREEFALL_FAKE_ANSWERS", null)
            file.delete()
        }
    }

    // ---- the bubble -----------------------------------------------------------------------

    /** Verify: an accessibility overlay needs no "display over other apps"; the bubble starts at the right edge, mid height. */
    @Test fun theBubbleShowsWithoutTheOverlayPermission() {
        assertFalse("this app may draw over other apps", Settings.canDrawOverlays(ctx))
        waitFor("the bubble", 5_000) { up(ov.bubble.info).takeIf { it } }
        val r = onScreen(ov.bubble.root)
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        Log.i(TAG, "verify: bubble at $r on $d with canDrawOverlays false")
        assertEquals(d.right, r.right)
        assertTrue("$r not at mid height", kotlin.math.abs(r.centerY() - d.centerY()) < d.height() / 10)
        assertTrue("own rects ${s.ownRects} miss the bubble", s.ownRects.any { it.contains(r) })
        // Accessibility: a description and 48 dp.
        val min = (Tuning.TOUCH_DP * ctx.resources.displayMetrics.density).toInt()
        assertTrue(r.height() >= min && r.width() >= min)
        assertTrue(main { ov.bubble.info.contentDescription.toString() }.startsWith("Freefall"))
    }

    /** Rule 1: the box gives Dry-run in Whole phone unless the user picks otherwise; Background picks This app. */
    @Test fun rule1_theBoxDefaultsToDryRunAndWholePhone() {
        default()
        Device.onMain { ov.openBox() }
        val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        assertTrue(main { box.modes.getValue(Mode.DryRun).isChecked })
        assertTrue(main { box.whole.isChecked && !box.thisApp.isChecked })
        // The keyboard comes up with the box.
        waitFor("the keyboard", 5_000) { s.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.takeIf { it } }
        Device.onMain { box.modes.getValue(Mode.Background).isChecked = true }
        assertTrue(main { box.thisApp.isChecked })
        Device.onMain { box.modes.getValue(Mode.DryRun).isChecked = true; box.whole.isChecked = true }
        // Go: box and keyboard are gone before the task starts (its consent is asked inside task()).
        var atConsent: String? = null
        val hooks = object : Hooks by ov {
            override suspend fun consent(all: List<String>, new: List<String>): Boolean {
                atConsent = main { "box ${ov.box != null}, keyboard ${s.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }}" }
                return true
            }
        }
        s.hooks = hooks
        s.brainConfig = brainConfig("fake:demo")
        Device.onMain { box.text.setText("search for Jev") }
        tap(box.go)
        // The demo's first step is drawn as Dry-run's plan.
        waitFor("a Dry-run mark", 30_000) { main { ov.marks() }.firstOrNull { it.label?.startsWith("Dry-run") == true } }
        assertEquals("box false, keyboard false", atConsent)
    }

    // ---- Stop -----------------------------------------------------------------------------

    private fun stopDuringWait(press: () -> Unit) = scripted("wait 4000\ntype #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        val t = default()
        val seen = Yes()
        s.hooks = seen
        runBlocking { s.task("search for Jev", Mode.Background, thisApp = true) }
        // Stop shows for a task given through the API too.
        waitFor("Stop", 10_000) { stopShown().takeIf { it } }
        waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
        Thread.sleep(500)
        press()
        // Paused is the brain's answer to the nack.
        waitFor("Paused", 10_000) { seen.labels.takeIf { "Paused" in it } }
        Thread.sleep(5_000)
        assertNull("a command acted after Stop", query(t).value)
        // The claim ends with the task's frames.
        waitFor("Stop gone", 20_000) { (!stopShown()).takeIf { it } }.let {}
    }

    @Test fun theStopButtonStops() = stopDuringWait { tap(ov.bubble.stop) }

    /**
     * Volume Down twice is Stop, and the keys are only watched (onKeyEvent says false).
     * The events are handed to onKeyEvent directly: on this emulator neither `input keyevent` nor a console
     * hardware key ever reaches it (README, Device facts), so a real press cannot be tested here.
     */
    @Test fun volumeDownTwiceStops() = stopDuringWait {
        val t0 = android.os.SystemClock.uptimeMillis()
        val ev = { at: Long -> android.view.KeyEvent(at, at, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, 0) }
        assertFalse(s.onKeyEvent(ev(t0)))
        assertFalse(s.onKeyEvent(ev(t0 + Tuning.DOUBLE_PRESS_MS / 3)))
    }

    /** Two presses further apart than the double press are not Stop. */
    @Test fun volumeDownTwiceSlowlyDoesNotStop() = scripted("wait 4000\ntype #1 \"Jev\"\n---\ndone \"found\"") {
        val t = default()
        val seen = Yes()
        s.hooks = seen
        runBlocking { s.task("search for Jev", Mode.Background, thisApp = true) }
        waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
        val t0 = android.os.SystemClock.uptimeMillis()
        val ev = { at: Long -> android.view.KeyEvent(at, at, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, 0) }
        s.onKeyEvent(ev(t0)); s.onKeyEvent(ev(t0 + Tuning.DOUBLE_PRESS_MS + 200))
        waitFor("the typing", 20_000) { query(t).value?.takeIf { it == "Jev" } }
        assertFalse("Paused after slow presses", "Paused" in seen.labels)
    }

    /** Rule 7: no acting mode without Stop on screen; Dry-run still runs. */
    @Test fun rule7_actingModesAreRefusedWhenStopCannotShow() {
        default()
        Device.onMain { s.overlay?.close(); s.overlay = Overlay(s) { _, _ -> throw WindowManager.BadTokenException("test") }.also { it.start() } }
        try {
            for (mode in listOf(Mode.Background, Mode.Drive)) {
                val e = runCatching { runBlocking { s.task("search for Jev", mode, thisApp = true, driveConsent = true) } }.exceptionOrNull()
                assertTrue("$mode: $e", e is IllegalStateException && e.message!!.contains("Stop"))
            }
            val done = java.util.concurrent.atomic.AtomicBoolean()
            s.hooks = object : Hooks {
                override suspend fun consent(all: List<String>, new: List<String>) = true
                override fun task(update: freefall.core.TaskUpdated) { if (update.state == "done") done.set(true) }
            }
            s.brainConfig = brainConfig("fake:demo")
            runBlocking { s.task("search for Jev", Mode.DryRun, thisApp = true) }
            waitFor("Dry-run done", 30_000) { done.get().takeIf { it } }
        } finally {
            runBlocking { s.shutdown() }
            Device.onMain { s.overlay?.close(); s.overlay = Overlay(s).also { it.start() } }
        }
    }

    // ---- the confirmation pill ------------------------------------------------------------

    @Test fun thePillAnswersCancelAllowAndNothing() = withScope { scope ->
        val t = default()
        val brain = Brain()
        val session = session(scope, brain, Mode.Background, t)
        val seq = brain.of("media.frame.meta").last().getLong("seq")
        val table = brain.of("ax.elements").last().getString("table")
        // Cancel.
        brain.confirm("c1", 30.0)
        tap(pill().cancel)
        assertFalse(brain.reply("c1"))
        waitFor("the pill down", 5_000) { (main { ov.pill } == null).takeIf { it } }
        // Allow, with a command waiting: it does not act while the pill is up.
        brain.confirm("c2", 30.0)
        val p = pill()
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"a","line":"type #1 \"Jev\"","seq":$seq,"element":{"table":"$table","n":1}}]}""")
        Thread.sleep(1_500)
        assertTrue("a command answered while the pill is up: ${brain.results()}", brain.results().isEmpty())
        assertNull(query(t).value)
        tap(p.allow)
        assertTrue(brain.reply("c2"))
        waitFor("the command done", 10_000) { brain.results().firstOrNull() }
        assertEquals("Jev", waitFor("Jev typed", 5_000) { query(t).value })
        // No answer: no, when the countdown ends, and the pill comes down.
        brain.confirm("c3", 2.0)
        pill()
        val at = System.currentTimeMillis()
        assertFalse(brain.reply("c3"))
        assertTrue(System.currentTimeMillis() - at in 1_000..5_000)
        waitFor("the pill down", 5_000) { (main { ov.pill } == null).takeIf { it } }
        runBlocking { session.close() }
    }

    /** An Allow in the pill's first half second is not counted (the Mac's approveSettle). */
    @Test fun anAllowAsThePillAppearsIsNotCounted() {
        Device.onMain {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            main.post(object : Runnable { override fun run() { ov.pill?.allow?.performClick() ?: main.post(this) } })
        }
        val answer = runBlocking { withTimeout(10_000) { ov.confirm("Press Search", 2.0) } }
        assertFalse(answer)
    }

    /** The pill never covers Stop: with the bubble dragged to the top, the pill goes to the bottom. */
    @Test fun thePillDoesNotCoverStop() {
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            val at = onScreen(ov.bubble.info)
            shell("input swipe ${at.centerX()} ${at.centerY()} ${at.centerX()} ${at.height()} 600")
            waitFor("the bubble at the top", 5_000) { onScreen(ov.bubble.root).takeIf { it.top < at.top / 2 } }
            Thread.sleep(300)
            withScope { scope ->
                val j = scope.async { ov.confirm("Press Search", 30.0) }
                val p = pill()
                val pillAt = onScreen(p.root)
                val stop = onScreen(ov.bubble.stop)
                assertFalse("the pill $pillAt covers Stop $stop", Rect.intersects(pillAt, stop))
                tap(p.cancel)
                runBlocking { assertFalse(j.await()) }
            }
            // Back to mid height for the other tests.
            val now = onScreen(ov.bubble.info)
            shell("input swipe ${now.centerX()} ${now.centerY()} ${now.centerX()} ${at.centerY()} 600")
            waitFor("the bubble back", 5_000) { onScreen(ov.bubble.info).takeIf { kotlin.math.abs(it.centerY() - at.centerY()) < at.height() } }
        } finally {
            release()
        }
    }

    /** Rule 6: a pill that cannot be shown is a no, at once. */
    @Test fun rule6_aPillThatCannotShowIsNo() = withScope { scope ->
        val broken = Overlay(s) { _, _ -> throw WindowManager.BadTokenException("test") }
        Device.onMain { broken.start() }
        try {
            val brain = Brain()
            val hooks = object : Hooks by broken { override suspend fun consent(all: List<String>, new: List<String>) = true }
            val session = session(scope, brain, Mode.DryRun, null, hooks)
            brain.confirm("c1", 30.0)
            assertFalse(brain.reply("c1", 3_000))
            runBlocking { session.close() }
        } finally {
            Device.onMain { broken.close() }
            // The broken overlay published no rectangles of its own: the real one's again.
            Device.onMain { ov.showBubble(false); ov.showBubble(true) }
        }
    }

    /** The whole path: the brain asks before pressing Search, Allow lets the step act. */
    @Test fun allowLetsTheBrainsStepAct() = scripted("type #1 \"Jev\"\npress #2\n---\ndone \"found\"", """{"risk":4}""") {
        val t = default()
        s.hooks = Yes()
        runBlocking { s.task("search for Jev", Mode.Background, thisApp = true) }
        // With risk 4 every step asks (typing too): each pill is allowed, the first before anything changed.
        var asked = 0
        waitFor("Results for Jev", 60_000) {
            main { ov.pill }?.takeIf { up(it.root) }?.let { p ->
                if (asked++ == 0) assertFalse(nodes(t).any { it.says("Results for") })
                Thread.sleep(Tuning.CONFIRM_SETTLE_MS + 200)
                tap(p.allow)
                waitFor("the pill down", 5_000) { (main { ov.pill } !== p).takeIf { it } }
            }
            nodes(t).any { it.says("Results for Jev") }.takeIf { it }
        }
        Log.i(TAG, "allowed $asked confirmations")
        assertTrue(asked > 0)
    }

    // ---- rule 5: own windows --------------------------------------------------------------

    /** The bubble with Stop, and the task box, are black in frames of both scopes and in no element table. */
    @Test fun rule5_ownWindowsAreBlackInFramesAndInNoTable() {
        val t = default()
        fun check(vararg own: View) {
            Thread.sleep(500) // any move settled
            val rects = own.map(::onScreen)
            for (sc in listOf(Screen(s, null), Screen(s, t))) {
                val pic = Device.picture(Device.grabFrame(sc))
                rects.forEach { assertTrue("$it in ${sc.target}", pic.allBlack(it)) }
                val found = runBlocking { sc.tree() }.flatMap(Device::flatten)
                    .filter { it.says("Freefall") || it.says("Stop") || it.placeholder == "What should Freefall do?" }
                assertTrue("own nodes in the table: $found", found.isEmpty())
            }
        }
        // The bubble with Stop.
        val release = runBlocking { ov.claimStop() }
        assertNotNull(release)
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            check(ov.bubble.root)
            // Verify: the display's own screenshot does show it (left of the word, on the button's red).
            val shot = Device.automation.takeScreenshot()
            val stop = onScreen(ov.bubble.stop)
            val red = shot.getPixel(stop.left + stop.width() / 10, stop.centerY())
            Log.i(TAG, "verify: Stop in the display screenshot is ${Integer.toHexString(red)}")
            assertTrue(Device.near(red, 0xFFD93025.toInt()))
            // Nothing of ours covers Stop: no task box while it shows.
            Device.onMain { ov.openBox() }
            assertNull(main { ov.box })
        } finally {
            release!!()
        }
        // The bubble with the task box.
        waitFor("Stop gone", 5_000) { (!stopShown()).takeIf { it } }
        Device.onMain { ov.openBox() }
        val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        check(ov.bubble.root, box.root)
    }

    // ---- Guide: marks ---------------------------------------------------------------------

    @Test fun guidePointsAndClears() = withScope { scope ->
        // The home screen: no password field near the point.
        Device.home()
        Thread.sleep(1_000)
        val brain = Brain()
        val session = session(scope, brain, Mode.Guide, null)
        val seq = brain.of("media.frame.meta").last().getLong("seq")
        val m = brain.mapping()
        brain.commands("point 100 200 \"here\"", seq = seq, id = "p")
        val r = waitFor("an answer", 10_000) { brain.results().firstOrNull() }
        assertEquals("overlay", r.getJSONObject("observed").getString("via"))
        val mark = waitFor("the mark", 5_000) { main { ov.marks() }.firstOrNull() }
        assertEquals("here", mark.label)
        assertEquals(m.toScreenX(100), mark.box.centerX().toDouble(), 1.0)
        assertEquals(m.toScreenY(200), mark.box.centerY().toDouble(), 1.0)
        // Verify: the mark is on the display but in no Whole phone frame (the ink layer is in no window list).
        val around = Rect(mark.box.left.toInt() - 4, mark.box.top.toInt() - 4, mark.box.right.toInt() + 4, mark.box.bottom.toInt() + 4)
        val shot = Device.automation.takeScreenshot()
        assertTrue("the mark is not on the display", (around.left until around.right).any { x -> (around.top until around.bottom).any { y -> Device.near(shot.getPixel(x, y), 0xFF00C853.toInt()) } })
        assertFalse("the mark is in a frame", Device.picture(Device.grabFrame(Screen(s, null))).anyNear(around, 0xFF00C853.toInt()))
        brain.commands("clear", seq = seq, id = "c")
        waitFor("no marks", 5_000) { main { ov.marks() }.isEmpty().takeIf { it } }
        runBlocking { session.close() }
    }

    /** Rule 4: a mark over a password field is not drawn. */
    @Test fun rule4_noMarkOverAPasswordField() = withScope { scope ->
        val t = default()
        val pw = waitFor("the password field", 10_000) { nodes(t).firstOrNull { it.secure } }
        val brain = Brain()
        val session = session(scope, brain, Mode.Guide, null)
        val seq = brain.of("media.frame.meta").last().getLong("seq")
        val m = brain.mapping()
        val x = m.toFrameX(pw.rect[0] + pw.rect[2] / 2.0)
        val y = m.toFrameY(pw.rect[1] + pw.rect[3] / 2.0)
        // One on the field, then one far below it: once the second is drawn, the first was dealt with.
        brain.commands("point $x $y \"secret\"", seq = seq, id = "a")
        brain.commands("point $x ${m.frameH - 20} \"below\"", seq = seq, id = "b")
        waitFor("two answers", 10_000) { brain.results().takeIf { it.size == 2 } }
        val marks = waitFor("the mark below", 5_000) { main { ov.marks() }.takeIf { ms -> ms.any { it.label == "below" } } }
        assertEquals(listOf("below"), marks.map { it.label })
        runBlocking { session.close() }
    }
}
