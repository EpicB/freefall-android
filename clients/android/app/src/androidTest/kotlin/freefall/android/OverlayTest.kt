package freefall.android

import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.android.Device.FIXTURE
import freefall.android.Device.shell
import freefall.android.Device.waitFor
import freefall.core.AxNode
import freefall.core.BrainEvent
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
        Device.onMain { ov.closeBox(); ov.showBubble(true) } // a box left open by a test that failed keeps the bubble away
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
    private fun stopShown() = main { ov.bubble.stop.visibility == View.VISIBLE && ov.bubble.stop.isAttachedToWindow }

    private fun default(): Target = Device.start(FIXTURE).let { Device.waitFixtureInFront(s) }
    private fun nodes(t: Target) = Device.treeOf(s, t)
    private fun AxNode.says(text: String) = listOf(title, label, value).any { it?.contains(text) == true }
    private fun query(t: Target) = waitFor("the query field", 10_000) { nodes(t).firstOrNull { it.role == "field" && it.placeholder == "Search" } }

    /** The overlay's hooks, with consent yes and every label kept. */
    private inner class Yes : Hooks by ov {
        val labels: MutableList<String> = Collections.synchronizedList(mutableListOf())
        // Kept after the overlay has it: a test that sees an entry here can read what the overlay made of it.
        override fun label(label: String, detail: String?) { ov.label(label, detail); labels += label }
        override fun task(update: freefall.core.TaskUpdated) { ov.task(update); labels += "task:${update.state}" }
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
        // A line left on the bubble by an earlier hold or reply: a typed task starts without it (review of phase 13).
        ov.say("an older line")
        Device.onMain { ov.openBox() }
        val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        assertTrue(main { box.modes.getValue(Mode.DryRun).isChecked })
        assertTrue(main { box.whole.isChecked && !box.thisApp.isChecked })
        // The keyboard comes up with the box.
        waitFor("the keyboard", 5_000) { s.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.takeIf { it } }
        Device.onMain { box.modes.getValue(Mode.Background).isChecked = true }
        assertTrue(main { box.thisApp.isChecked })
        assertFalse("Whole phone can be picked with Background", main { box.whole.isEnabled })
        Device.onMain { box.modes.getValue(Mode.DryRun).isChecked = true; box.whole.isChecked = true }
        assertTrue(main { box.whole.isEnabled && box.whole.isChecked })
        // Go: box and keyboard are gone before the task starts (its consent is asked inside task()).
        var atConsent: String? = null
        val hooks = object : Hooks by ov {
            override suspend fun consent(all: List<String>, new: List<String>): Boolean {
                atConsent = main { "box ${ov.box != null}, keyboard ${s.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }}, caption '${ov.bubble.caption.text}'" }
                return true
            }
        }
        s.hooks = hooks
        s.brainConfig = brainConfig("fake:demo")
        Device.onMain { box.text.setText("search for Jev") }
        tap(box.go)
        // The demo's first step is drawn as Dry-run's plan.
        waitFor("a Dry-run mark", 30_000) { main { ov.marks() }.firstOrNull { it.label?.startsWith("Dry-run") == true } }
        assertEquals("box false, keyboard false, caption ''", atConsent)
    }

    /**
     * The keyboard's own key gives the task, as Go does. Found in the phase 13 review: with large text on a
     * phone-sized display the keyboard covers the box's Close and Go.
     */
    @Test fun theKeyboardsOwnKeyGivesTheTask() {
        default()
        Device.onMain { ov.openBox() }
        val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        // With no task typed the key does nothing, like Go.
        Device.onMain { box.text.onEditorAction(EditorInfo.IME_ACTION_GO) }
        assertTrue("the key closed a box with no task in it", main { ov.box === box })
        s.hooks = Yes()
        s.brainConfig = brainConfig("fake:demo")
        // As the keyboard does it: its action key ends in TextView.onEditorAction.
        Device.onMain { box.text.setText("search for Jev"); box.text.onEditorAction(EditorInfo.IME_ACTION_GO) }
        waitFor("the box closed by the keyboard's key", 5_000) { main { ov.box == null }.takeIf { it } }
        // The demo's first step is drawn as Dry-run's plan: the task was given, in the box's mode.
        waitFor("a Dry-run mark", 30_000) { main { ov.marks() }.firstOrNull { it.label?.startsWith("Dry-run") == true } }
        assertEquals("the keyboard does not show its key as Go", EditorInfo.IME_ACTION_GO, main { box.text.imeOptions and EditorInfo.IME_MASK_ACTION })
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
     * Here the events are handed to onKeyEvent directly; [volumeDownTwiceOnARealKeyStops] presses a real key.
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

    /** A hardware keyboard with a Volume Down key, made with the system's `uinput` tool: its presses reach the service as a phone's key does. */
    private class Keys : AutoCloseable {
        private val fds = Device.automation.executeShellCommandRw("uinput -")
        private val out = android.os.ParcelFileDescriptor.AutoCloseOutputStream(fds[1]).writer()
        private fun send(json: String) { out.write(json + "\n"); out.flush() }
        init {
            send("""{"id": 1, "command": "register", "name": "Freefall test keys", "vid": 6353, "pid": 4660, "bus": "usb", "configuration": [{"type": 100, "data": [1]}, {"type": 101, "data": [114]}]}""")
            waitFor("the test keyboard", 10_000) { android.view.InputDevice.getDeviceIds().any { android.view.InputDevice.getDevice(it)?.name == "Freefall test keys" }.takeIf { it } }
            Thread.sleep(300)
        }
        fun volumeDown() {
            send("""{"id": 1, "command": "inject", "events": [1, 114, 1, 0, 0, 0]}"""); Thread.sleep(50)
            send("""{"id": 1, "command": "inject", "events": [1, 114, 0, 0, 0, 0]}""")
        }
        override fun close() { runCatching { out.close() }; runCatching { fds[0].close() } }
    }

    /**
     * Volume Down twice on a real key is Stop, and the system still gets the keys (the volume panel shows).
     * `input keyevent` is no use here: injected keys never pass an accessibility service's key filter.
     */
    @Test fun volumeDownTwiceOnARealKeyStops() {
        val volume = Regex("volume is (\\d+)").find(shell("cmd media_session volume --stream 3 --get"))!!.groupValues[1]
        val keys = Keys()
        try {
            stopDuringWait {
                keys.volumeDown(); Thread.sleep(200); keys.volumeDown()
                val panel = waitFor("the volume panel: the keys were not consumed", 5_000) { shell("dumpsys window windows").contains("VolumeDialogImpl").takeIf { it } }
                assertTrue(panel)
            }
        } finally {
            keys.close()
            shell("cmd media_session volume --stream 3 --set $volume")
            waitFor("the volume panel gone", 15_000) { (!shell("dumpsys window windows").contains("VolumeDialogImpl")).takeIf { it } }
        }
    }

    /** A drag of the bubble by (dx, dy), handed to its touch listener, which reads raw deltas only. */
    private fun drag(dx: Float, dy: Float) = Device.onMain {
        val t = android.os.SystemClock.uptimeMillis()
        for ((action, x, y) in listOf(Triple(android.view.MotionEvent.ACTION_DOWN, 0f, 0f), Triple(android.view.MotionEvent.ACTION_MOVE, dx, dy), Triple(android.view.MotionEvent.ACTION_UP, dx, dy))) {
            val e = android.view.MotionEvent.obtain(t, t, action, x, y, 0)
            ov.bubble.info.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    /** Rule 7: wherever the bubble is dragged, Stop stays on the screen, and the bubble's real place stays own (rule 5). */
    @Test fun rule7_stopCannotBeDraggedOffTheScreen() {
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val home = onScreen(ov.bubble.root)
            for ((dx, dy) in listOf(0f to 5000f, -5000f to 0f, 0f to -5000f, 5000f to 0f)) {
                val before = onScreen(ov.bubble.root)
                drag(dx, dy)
                waitFor("the bubble moved by $dx, $dy", 5_000) { onScreen(ov.bubble.root).takeIf { it != before } }
                Thread.sleep(500)
                val stop = onScreen(ov.bubble.stop); val root = onScreen(ov.bubble.root)
                Log.i(TAG, "verify: dragged by $dx, $dy: bubble $root, Stop $stop on $d, own ${s.ownRects}")
                assertTrue("Stop $stop is off the screen $d after a drag by $dx, $dy", d.contains(stop))
                assertTrue("own rects ${s.ownRects} miss the bubble $root", s.ownRects.any { it.contains(root) })
            }
            // Back where the other tests expect it: the right edge, mid height.
            drag(0f, (home.top - onScreen(ov.bubble.root).top).toFloat())
            waitFor("the bubble back", 5_000) { onScreen(ov.bubble.root).takeIf { kotlin.math.abs(it.top - home.top) <= 2 && it.right == d.right } }
        } finally {
            release()
        }
    }

    /**
     * Rule 5: a window of ours that is not where the overlay put it stays own where it is, and is put back.
     * (After a turn the system can report a window's old place late; here the test moves the window itself.)
     */
    @Test fun rule5_aWindowAwayFromItsPlaceIsOwnAndPutBack() {
        default()
        val wm = s.getSystemService(WindowManager::class.java)
        val root = ov.bubble.root
        waitFor("the bubble", 5_000) { up(root).takeIf { it } }
        Thread.sleep(300) // measured
        val home = onScreen(root)
        val missed = mutableListOf<String>()
        main { wm.updateViewLayout(root, WindowManager.LayoutParams().apply { copyFrom(root.layoutParams as WindowManager.LayoutParams); x -= 300 }) }
        val back = waitFor("the bubble back at $home", 5_000) {
            val (at, own) = main { IntArray(2).also(root::getLocationOnScreen).let { Rect(it[0], it[1], it[0] + root.width, it[1] + root.height) } to s.ownRects }
            if (own.none { it.contains(at) }) missed += "$at not in $own"
            at.takeIf { it == home && home in own }
        }
        Log.i(TAG, "verify: the bubble is back at $back, own ${s.ownRects}")
        assertTrue("the bubble was outside the own rects: $missed", missed.isEmpty())
    }

    /** Rule 7: when the display turns, the bubble with Stop and an open pill go back inside it, their new places are own, and the pill is not on Stop. */
    @Test fun rule7_stopStaysOnScreenWhenTheDisplayTurns() {
        default() // an app that turns with the display
        val wm = s.getSystemService(WindowManager::class.java)
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            withScope { scope ->
                val j = scope.async { ov.confirm("Press Search", 30.0) }
                val p = pill()
                Device.automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
                val d = waitFor("the turned display", 10_000) { wm.maximumWindowMetrics.bounds.takeIf { it.width() > it.height() } }
                Thread.sleep(Tuning.REFIT_SETTLE_MS + 1500) // the windows are fitted, and their real places measured again
                assertTrue("Stop went with the turn", stopShown())
                assertTrue("the pill went before it could be measured", up(p.root))
                val root = onScreen(ov.bubble.root); val stop = onScreen(ov.bubble.stop); val pillAt = onScreen(p.root)
                val lp = main { ov.bubble.root.layoutParams as WindowManager.LayoutParams }
                Log.i(TAG, "verify: landscape $d: bubble $root (params ${lp.x}, ${lp.y}), Stop $stop, pill $pillAt, own ${s.ownRects}")
                assertTrue("Stop $stop is off the screen $d", d.contains(stop))
                assertTrue("the pill $pillAt is off the screen $d", d.contains(pillAt))
                assertFalse("the pill $pillAt covers Stop $stop", Rect.intersects(pillAt, stop))
                for (r in listOf(root, pillAt)) assertTrue("own rects ${s.ownRects} miss $r", s.ownRects.any { it.contains(r) })
                // The system's own list of windows: what a view says about its place can be stale after a turn.
                val real = s.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                    .map { w -> Rect().also(w::getBoundsInScreen) }
                Log.i(TAG, "verify: the system has our windows at $real")
                for (r in listOf(root, pillAt)) assertTrue("the system has our windows at $real, a view says $r", real.any { it.contains(r) })
                for (r in real) assertTrue("our window $r is off the screen $d", d.contains(r))
                for (r in real) assertTrue("own rects ${s.ownRects} miss our window $r", s.ownRects.any { it.contains(r) })
                tap(p.cancel)
                runBlocking { assertFalse(j.await()) }
            }
        } finally {
            Device.automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
            Device.automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
            // The unfreeze writes back the system's own copy of the frozen rotation, which can still be the turned one.
            Device.shell("settings put system user_rotation 0")
            release()
            waitFor("the display upright again", 10_000) { wm.maximumWindowMetrics.bounds.takeIf { it.height() > it.width() } }
            Thread.sleep(Tuning.REFIT_SETTLE_MS + 500)
        }
    }

    /** A task cancelled just as it takes Stop gives Stop back: the claim is not lost with the cancelled call. */
    @Test fun stopIsGivenBackWhenATaskIsCancelledAsItStarts() {
        withScope { scope ->
            val wm = s.getSystemService(WindowManager::class.java)
            val job = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) { s.task("search for Jev", Mode.DryRun) }
            lateinit var mine: Overlay
            Device.onMain {
                s.overlay?.close()
                // Showing the bubble for the claim cancels the call that asked for it.
                mine = Overlay(s) { v, lp -> if (job.isActive) job.cancel(); wm.addView(v, lp) }.also { it.start(); it.showBubble(false) }
                s.overlay = mine
            }
            try {
                job.start()
                runBlocking { job.join() }
                assertTrue(job.isCancelled)
                waitFor("Stop given back", 5_000) { main { !mine.bubble.stop.isAttachedToWindow }.takeIf { it } }
            } finally {
                runBlocking { s.shutdown() }
                Device.onMain { s.overlay?.close(); s.overlay = Overlay(s).also { it.start() } }
            }
        }
    }

    /** Back closes the task box (the first Back may only close the keyboard). */
    @Test fun backClosesTheBox() {
        default()
        Device.onMain { ov.openBox() }
        try {
            waitFor("the box with the focus", 10_000) { main { ov.box?.root?.hasWindowFocus() == true }.takeIf { it } }
            waitFor("the box closed by Back", 10_000) {
                if (main { ov.box } == null) true else { shell("input keyevent KEYCODE_BACK"); Thread.sleep(500); null }
            }
        } finally {
            Device.onMain { ov.showBubble(false); ov.showBubble(true) } // closes a box that stayed open
        }
    }

    /** The brain's idle label is Listening, but this phone does not listen then: the bubble says Idle. */
    @Test fun theBrainsIdleLabelIsNotShownAsListening() {
        runBlocking { ov.claimStop() }!!() // as a new task does: the last task's Done or error is cleared
        ov.label("Working", "step 1")
        assertEquals(Overlay.State.Working to "step 1", main { ov.state to ov.step })
        ov.label("Listening", null)
        assertEquals(Overlay.State.Idle to null, main { ov.state to ov.step })
    }

    /** An error is shown whole: the reason a task got no picture is longer than the three lines a reply gets. So is what a task says at its end. */
    @Test fun anErrorIsShownWhole() {
        val long = "No picture of the screen: reading the screen took 812 ms: 5 windows, read 230, wait and pictures 410, read 172; " +
            "the limit is 400 ms while a password field is on screen."
        // How many characters the bubble leaves out, once its caption is laid out with this text.
        fun cut() = waitFor("the caption", 5_000) {
            main { ov.bubble.caption.takeIf { it.text.toString() == long && !it.isLayoutRequested }?.layout?.let { l -> l.getEllipsisCount(l.lineCount - 1) } }
        }
        runBlocking { ov.claimStop() }!!() // as a task does: the last one's Done or error is cleared
        ov.say(long)
        assertTrue("a reply keeps to three lines", cut() > 0)
        ov.task((BrainEvent.parse("""{"type":"task.updated","data":{"task_id":1,"state":"done","title":"t","notes":["$long"]}}""") as BrainEvent.Task).v)
        assertEquals(Overlay.State.Done, main { ov.state })
        assertEquals(0, cut())
        runBlocking { ov.claimStop() }!!()
        ov.error("refused", long)
        assertEquals(0, cut())
        runBlocking { ov.claimStop() }!!() // as the next task does: the error is cleared
        ov.label("Listening", null)
    }

    /** What a task says at its end is shown, but not over the answer it gave just before. */
    @Test fun theLastWordsDoNotReplaceTheAnswer() {
        fun end(closing: String, before: () -> Unit): String? {
            runBlocking { ov.claimStop() }!!() // a new task
            before()
            ov.ran("done \"$closing\"", null)
            ov.task((BrainEvent.parse("""{"type":"task.updated","data":{"task_id":1,"state":"done","title":"t","notes":["$closing"]}}""") as BrainEvent.Task).v)
            return main { ov.caption }
        }
        val answer = "It is 21 degrees"
        assertEquals(answer, end("Told the user") { ov.say(answer); ov.ran("say \"$answer\"", null); ov.ran("point 5 5 \"here\"", null) })
        assertEquals("Dark mode is on", end("Dark mode is on") { ov.say("One moment"); ov.ran("press #2", null) })
        assertEquals("It is off", end("It is off") { ov.say("Let me look"); ov.ran("inspect 0 0 9 9", null) })
        assertEquals("the next task's own", end("the next task's own") {})
        runBlocking { ov.claimStop() }!!()
        ov.label("Listening", null)
    }

    /**
     * Rule 7: Stop keeps its whole height however much the bubble says. Found in phase 10: the window was sized
     * from a measure at another width than it is laid out at, and Stop got what was left (103 px of 126, and 0
     * under a long error).
     */
    @Test fun rule7_stopKeepsItsSizeUnderALongError() {
        val release = runBlocking { ov.claimStop() }!!
        try {
            ov.error("refused", "The Demo model is scripted and runs in dry-run only. Switch to Dry-run, or pick a real model for Background or Drive.")
            val full = main { ov.bubble.stop.let { b -> b.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); b.measuredHeight } }
            val r = waitFor("Stop laid out under the error", 5_000) {
                main { ov.bubble.caption.takeIf { it.lineCount > 3 && !ov.bubble.root.isLayoutRequested } }?.let { onScreen(ov.bubble.stop) }
            }
            Log.i(TAG, "verify: Stop $r under an error of ${main { ov.bubble.caption.lineCount }} lines, its own height $full")
            assertEquals("Stop squeezed: $r", full, r.height())
        } finally {
            release()
            ov.label("Listening", null)
        }
    }

    /**
     * Rule 7: Stop holds its place on the screen while it shows, whatever the bubble says, so a finger on its
     * way to Stop still lands on it. Found in the phase 10 review: Stop sat under the text, so it went up when a
     * task began and down under a caption, and a real tap missed it once in a whole run. Now it is above the text,
     * and the bubble under it keeps its own place as Stop comes and goes.
     */
    @Test fun rule7_stopHoldsItsPlaceWhateverTheBubbleSays() {
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        /** The bubble's top right corner: its text wraps under Stop, so its other sides do change. */
        fun corner() = onScreen(ov.bubble.info).let { it.right to it.top }
        val before = waitFor("the bubble at the right edge", 5_000) {
            corner().takeIf { main { !ov.bubble.root.isLayoutRequested } && onScreen(ov.bubble.root).right == d.right }
        }
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            /** Stop's place once the bubble shows these three lines and is laid out. */
            fun stopAfter(title: String, step: String, caption: String, change: () -> Unit): Rect {
                change()
                waitFor("the bubble saying $title, $step, $caption", 5_000) {
                    main { ov.bubble.let { b -> "${b.title.text}" == title && "${b.step.text}".startsWith(step) && "${b.caption.text}" == caption && !b.root.isLayoutRequested } }.takeIf { it }
                }
                Thread.sleep(300) // the window's own move, after the views are laid out
                return onScreen(ov.bubble.stop)
            }
            val long = "Opening the clock, then the alarm tab, then the list of alarms, to see which ones are already set for the morning."
            val hint = "Spoken tasks: " // the idle line that names the mode of a spoken task (phase 10)
            // At the right edge, where the window's left side moves, and dragged away from it, where its right side does.
            for (where in listOf("at the right edge", "away from the edge")) {
                if (where == "away from the edge") {
                    drag(-500f, 0f)
                    waitFor("the bubble away from the edge", 5_000) { onScreen(ov.bubble.root).takeIf { it.right < d.right - 100 } }
                }
                val idle = stopAfter("Idle", hint, "") { ov.say(""); ov.label("Listening", null) }
                if (where == "at the right edge") {
                    assertEquals("the bubble moved when Stop came in above it", before, corner())
                    assertTrue("Stop at $idle is not above the bubble at $before", idle.bottom <= before.second)
                }
                val seen = listOf(
                    "a task began" to stopAfter("Thinking", "", "") { ov.label("Thinking", null) },
                    "a long step showed" to stopAfter("Working", "scroll 540 1200 0 300", "") { ov.label("Working", "scroll 540 1200 0 300") },
                    "three lines were said" to stopAfter("Working", "scroll 540 1200 0 300", long) { ov.say(long) },
                    "the step got short" to stopAfter("Working", "tap 3", long) { ov.label("Working", "tap 3") },
                    "the words went" to stopAfter("Working", "tap 3", "") { ov.say("") },
                    "it was idle again" to stopAfter("Idle", hint, "") { ov.label("Listening", null) },
                )
                Log.i(TAG, "verify: $where, Stop at $idle while idle, then $seen")
                for ((what, at) in seen) assertEquals("$where, Stop moved when $what", idle, at)
            }
        } finally {
            release()
            ov.say(""); ov.label("Listening", null)
            // Back where the other tests expect it: the right edge.
            drag(5000f, 0f)
            waitFor("the bubble back", 5_000) { onScreen(ov.bubble.root).takeIf { it.right == d.right } }
        }
        waitFor("the bubble where it was before Stop came, with Stop gone", 5_000) { (corner() == before && !stopShown()).takeIf { it } }
    }

    /**
     * The bubble's window is as wide as what it says: the capsule hugs its title and the whole drop sits at the
     * screen's edge, also when only the title changes. Found in the phase 13 review: the title kept the width it was
     * last measured with, so "Thinking" in a window sized for "Idle" put most of the drop off the screen.
     */
    @Test fun theBubbleFitsItsTitleWhenOnlyTheTitleChanges() {
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val b = ov.bubble
        val release = runBlocking { ov.claimStop() }!! // also clears a Done or an Error that a test before this one left
        try {
            ov.say("")
            for (name in listOf("Thinking", "Paused", "Working")) {
                ov.label(name, null)
                val want = main { kotlin.math.ceil(b.title.paint.measureText(name)).toInt() + b.label.paddingLeft + b.label.paddingRight }
                waitFor("$name alone in a capsule $want px wide, with the whole drop at the screen's edge", 5_000) {
                    val label = onScreen(b.label); val drop = onScreen(b.drop)
                    (main { "${b.title.text}" == name && !b.root.isLayoutRequested } &&
                        kotlin.math.abs(label.width() - want) <= 2 && drop.left == label.right && drop.right == d.right).takeIf { it }
                }
                // Said again with nothing changed, as the brain's labels come: this is the measure the title kept.
                Thread.sleep(300)
                ov.label(name, null)
                Thread.sleep(300)
            }
        } finally {
            release()
            ov.say(""); ov.label("Listening", null)
        }
    }

    /**
     * Rule 7: Stop is at its place in one step, also with the system's animations on. Android slides a window that
     * moves and changes size at once, and touches follow the sliding window: the slide took 0.3 s, and in its first
     * 0.1 s a touch on the bubble's text reached Stop, and one on Stop's place the app underneath (review of phase
     * 10). The other tests cannot see this: they run with animations off.
     */
    @Test fun rule7_stopComesInAtOnceWithAnimationsOn() {
        val pid = android.os.Process.myPid()
        /** Where the system takes touches for our windows now. */
        fun touchable() = shell("dumpsys input").lineSequence()
            .filter { it.contains("ownerPid=$pid,") && !it.contains("NOT_TOUCHABLE") }
            .mapNotNull { Regex("touchableRegion=(.*?), ownerPid").find(it)?.groupValues?.get(1) }.joinToString()
        val scale = "global window_animation_scale"
        val was = shell("settings get $scale").trim()
        shell("settings put $scale 1")
        try {
            Thread.sleep(300)
            val idle = touchable()
            assertTrue("the bubble's window is not in the system's list: '$idle'", idle.startsWith("["))
            val seen = linkedSetOf(idle)
            val release = runBlocking { ov.claimStop() }!!
            try {
                val until = SystemClock.uptimeMillis() + 600
                while (SystemClock.uptimeMillis() < until) seen += touchable()
            } finally {
                release()
            }
            Log.i(TAG, "verify: with animations on, the bubble's window took touches at $seen as Stop came in")
            // A slide is some twenty places; one frame between the old place and the new is allowed.
            assertTrue("the window slid to its place: $seen", seen.size in 2..3)
        } finally {
            shell(if (was == "null") "settings delete $scale" else "settings put $scale $was")
            Thread.sleep(300)
        }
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
            // Stop came in above the bubble and the window went up by as much. For some 50 ms after that (39 to 47
            // measured) the system still takes touches at the window's old place, and a swipe sent at once misses
            // the text (README, "Known limits"). This test is about the pill, not about that moment.
            Thread.sleep(300)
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

    /**
     * An Allow on a panel that still fades in is not a yes. With the system's animations slowed down the fade outlasts
     * the settle time, which alone let such a touch through (review of phase 13). The other tests cannot see this:
     * they run with animations off.
     */
    @Test fun anAllowOnAPanelThatStillFadesInIsNotCounted() = withScope { scope ->
        val scale = "global animator_duration_scale"
        val was = shell("settings get $scale").trim()
        shell("settings put $scale 20") // the fade then takes 3.6 s
        try {
            waitFor("animations on in this app", 5_000) { android.animation.ValueAnimator.areAnimatorsEnabled().takeIf { it } }
            val j = scope.async { ov.confirm("Press Search", 30.0) }
            val p = pill()
            Thread.sleep(Tuning.CONFIRM_SETTLE_MS + 200)
            tap(p.allow)
            val alpha = main { p.root.alpha }
            assertTrue("the panel was whole when the tap came: nothing was tested", alpha < 1f)
            Thread.sleep(300)
            assertFalse("an Allow on a panel that was at most $alpha visible was counted", j.isCompleted)
            waitFor("the whole panel", 10_000) { main { p.root.alpha == 1f }.takeIf { it } }
            tap(p.allow)
            assertTrue(runBlocking { withTimeout(10_000) { j.await() } })
        } finally {
            shell(if (was == "null") "settings delete $scale" else "settings put $scale $was")
            Thread.sleep(300)
        }
    }

    /** The whole path: the brain asks before pressing Search, Allow lets the step act. */
    @Test fun allowLetsTheBrainsStepAct() = scripted("type #1 \"Jev\"\npress #2\n---\ndone \"found\"", """{"risk":4}""") {
        val t = default()
        val seen = Yes()
        s.hooks = seen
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
        // The brain's idle label comes around the task's end: the bubble keeps Done and does not say Listening.
        waitFor("done and idle", 20_000) { seen.labels.toList().takeIf { "task:done" in it && it.lastOrNull { l -> !l.startsWith("task:") } == "Listening" } }
        assertEquals(Overlay.State.Done to null, main { ov.state to ov.step })
        assertEquals("what the task says at its end", "found", main { ov.caption })
    }

    /**
     * The same for a tap by position on a spot that the question itself covers. The pictures taken while it is up have a
     * hole there, and the brain compares the spot with its newest picture: it refused the allowed tap and asked again.
     */
    @Test fun allowLetsATapUnderTheQuestionAct() {
        val t = default()
        val r = waitFor("the button", 10_000) { nodes(t).firstOrNull { it.role == "button" && it.title.equals("Search", ignoreCase = true) } }.rect
        val (x, y) = r[0] + r[2] / 2 to r[1] + r[3] / 2
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val k = Tuning.FRAME_LONG_EDGE.toDouble() / maxOf(d.width(), d.height())
        scripted("click ${(x * k).toInt()} ${(y * k).toInt()}\n---\ndone \"pressed\"", """{"risk":4}""") {
            val seen = Yes()
            s.hooks = seen
            runBlocking { s.task("press it", Mode.Background, thisApp = true) }
            val p = pill()
            assertTrue("the question at ${onScreen(p.root)} does not cover $x $y", onScreen(p.root).contains(x, y))
            Thread.sleep(2_000) // a person reads it first; the brain compares only when its picture is older than 1.5 s
            tap(p.allow)
            waitFor("the allowed tap", 10_000) { nodes(t).any { it.says("Results for") }.takeIf { it } }
            waitFor("done", 20_000) { ("task:done" in seen.labels).takeIf { it } }
            assertEquals("asked once", 1, seen.labels.count { it == "Waiting for you" })
        }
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
            check(ov.bubble.root, ov.bubble.stop)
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
        // The task box: the bubble makes way for it (review of phase 13), so the box is all of ours on the screen.
        waitFor("Stop gone", 5_000) { (!stopShown()).takeIf { it } }
        Device.onMain { ov.openBox() }
        val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        assertFalse("the bubble is up with the box", up(ov.bubble.root))
        check(box.root)
        // The bubble alone, once it is back.
        Device.onMain { ov.closeBox() }
        waitFor("the bubble back", 5_000) { up(ov.bubble.root).takeIf { it } }
        check(ov.bubble.root)
    }

    /**
     * The bubble makes way for the task box and comes back where it was. Found in the phase 13 review: the box is on
     * top, and where it reaches down to the bubble (the Keep listening row, a phone-sized display, large text, a
     * bubble dragged up) it cut through the bubble's label.
     */
    @Test fun theBubbleMakesWayForTheTaskBoxAndComesBack() {
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        fun settled(line: Boolean) = main { (ov.bubble.caption.visibility == View.VISIBLE) == line && !ov.bubble.root.isLayoutRequested } &&
            up(ov.bubble.root) && onScreen(ov.bubble.root).right == d.right
        try {
            ov.say("a line that makes the bubble as wide as it gets")
            waitFor("the bubble at the right edge with its line", 5_000) { settled(true).takeIf { it } }
            val home = onScreen(ov.bubble.root)
            tap(ov.bubble.info) // as the user opens the box: the bubble's window goes while it handles its own touch
            waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
            waitFor("the bubble away while the box is open", 5_000) { (!up(ov.bubble.root)).takeIf { it } }
            // What changes on the bubble meanwhile does not bring it back.
            ov.say("")
            Thread.sleep(500)
            assertFalse("a change of its line brought the bubble back with the box open", up(ov.bubble.root))
            Device.onMain { ov.closeBox() }
            // Back at the right edge with its top where it was, though it is narrower now: kept at its old left, it would stand off the edge.
            val back = waitFor("the bubble back at the right edge, its top at ${home.top}", 5_000) {
                onScreen(ov.bubble.root).takeIf { settled(false) && it.top == home.top }
            }
            assertTrue("the bubble did not change while it was away: $back, before $home", back.width() < home.width())
        } finally {
            Device.onMain { ov.closeBox() }
            ov.say("")
        }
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
        // A label that would fall off the bottom of the screen goes above its mark.
        val d = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        assertTrue("the label ${marks[0].labelBox} is off the screen $d", marks[0].labelBox!!.bottom <= d.bottom)
        runBlocking { session.close() }
    }
}
