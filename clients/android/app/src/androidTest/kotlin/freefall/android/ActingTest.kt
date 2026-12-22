package freefall.android

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Rect
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityWindowInfo
import android.view.WindowManager
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.android.Device.COVER
import freefall.android.Device.COVER_RECT
import freefall.android.Device.FIXTURE
import freefall.android.Device.shell
import freefall.android.Device.waitFor
import freefall.core.AxAction
import freefall.core.AxNode
import freefall.core.ConsentStore
import freefall.core.DeviceError
import freefall.core.Gesture
import freefall.core.Hooks
import freefall.core.Key
import freefall.core.Mode
import freefall.core.Session
import freefall.core.SessionConfig
import freefall.core.TaskUpdated
import freefall.core.UserInterrupted
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Phase 5 on the emulator: the executor, its guards, and whole tasks through the service API. */
@RunWith(AndroidJUnit4::class)
class ActingTest {
    private lateinit var s: FreefallService
    private val overlays = mutableListOf<android.view.View>()
    private val fixtureT = Target(FIXTURE, "Fixture")

    companion object {
        private const val TAG = "ActingTest"
        @JvmStatic @AfterClass fun restore() = Device.restoreSettings()
    }

    @Before fun setUp() {
        s = Device.service()
        // Phase 6's bubble is an own window that takes touches: these tests count and place own windows themselves.
        Device.onMain { s.overlay?.showBubble(false) }
        s.ownRects = emptyList()
    }

    @After fun tearDown() {
        runBlocking { s.shutdown() }
        s.hooks = object : Hooks {}
        s.brainConfig = "{}"
        overlays.forEach { runCatching { Device.removeOverlay(s, it) } }
        awake()
        Device.home()
    }

    // ---- helpers --------------------------------------------------------------------------

    private fun nodes(t: Target = fixtureT) = Device.treeOf(s, t)
    private fun AxNode.says(text: String) = listOf(title, label, value).any { it?.contains(text) == true }
    private fun shows(text: String) = nodes().any { it.says(text) }
    private fun node(match: (AxNode) -> Boolean) = waitFor("a node", 10_000) { nodes().firstOrNull(match) }
    private fun nodeSaying(text: String) = node { it.says(text) }
    private fun AxNode.cx() = rect[0] + rect[2] / 2.0
    private fun AxNode.cy() = rect[1] + rect[3] / 2.0
    private fun saw(text: String, ms: Long = 5_000) = waitFor("'$text' on screen", ms) { shows(text).takeIf { it } }

    private fun default(): Target = Device.start(FIXTURE).let { Device.waitFixtureInFront(s) }
    private fun play() { Device.start(FIXTURE, "play"); nodeSaying("pad: none") }
    private fun query() = node { it.role == "field" && it.placeholder == "Search" }
    private fun search() = node { it.role == "button" && it.title.equals("Search", ignoreCase = true) }
    private fun field() = node { it.role == "field" && it.placeholder == "field" }

    private fun act(h: Hands, g: Gesture, mode: Mode) = runBlocking { h.perform(g, mode) }
    private fun refused(code: String, block: () -> Any?) {
        try {
            block()
            fail("expected $code")
        } catch (e: DeviceError) {
            assertTrue("${e.error} is not $code", e.error.startsWith(code))
        }
    }

    private fun awake() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        waitFor("screen on and unlocked", 10_000) { s.screenUsable().takeIf { it } }
    }

    // ---- the Phase 5 table, against the executor -------------------------------------------

    @Test fun resultsForJevInBackground() {
        val t = default()
        val sc = Screen(s, t)
        assertEquals("ax-value", runBlocking { sc.act(query(), AxAction.Insert, "Jev") })
        val b = search()
        assertEquals("ax-press", act(Hands(s, t), Gesture.Tap(b.cx(), b.cy()), Mode.Background))
        saw("Results for Jev")
    }

    @Test fun resultsForJevInDrive() {
        val t = default()
        val h = Hands(s, null)
        val q = query()
        assertEquals("hid-events", act(h, Gesture.Tap(q.cx(), q.cy()), Mode.Drive))
        assertEquals("ax-insert", act(h, Gesture.TypeText("Jev"), Mode.Drive))
        val b = search()
        act(Hands(s, t), Gesture.Tap(b.cx(), b.cy()), Mode.Drive)
        saw("Results for Jev")
    }

    @Test fun drivePadGestures() {
        play()
        val h = Hands(s, fixtureT)
        val p = node { it.label == "pad" }
        act(h, Gesture.LongPress(p.cx(), p.cy()), Mode.Drive); saw("pad: long press")
        act(h, Gesture.DoubleTap(p.cx(), p.cy()), Mode.Drive); saw("pad: double tap")
        act(h, Gesture.Drag(p.cx() - 200, p.cy() - 100, p.cx() + 200, p.cy() + 100), Mode.Drive); saw("pad: stroke")
        act(h, Gesture.Tap(p.cx(), p.cy()), Mode.Drive); saw("pad: tap")
    }

    @Test fun driveScrollMovesAboutTheAmount() {
        play()
        val h = Hands(s, fixtureT)
        val r = nodeSaying("row 4")
        val asked = 400
        fun scrolled() = nodeSaying("scrolled ").title!!.removePrefix("scrolled ").trim().toInt()
        assertEquals("hid-events", act(h, Gesture.Scroll(r.cx(), r.cy(), 0, asked), Mode.Drive))
        Thread.sleep(300) // the list's last frame is drawn
        val y = scrolled()
        Thread.sleep(1000)
        val later = scrolled()
        Log.i(TAG, "verify: scroll asked $asked px, the list scrolled $y px, $later px 1 s later")
        assertTrue("scrolled $y for $asked", y in asked - 8..asked + 8)
        assertEquals("the list kept rolling", y, later)
    }

    // ---- phase 10: gestures in parts, wheels ----------------------------------------------

    /** The fixture's wheel screen; the hours and the minutes wheels as they are on arrival (12 and 30). */
    private fun wheels(): Pair<AxNode, AxNode> {
        Device.start(FIXTURE, "wheel"); nodeSaying("wheel 12 30")
        // The wheel itself: its own children (the values above and below the middle) say a and b.
        fun wheel(a: String, b: String) = node { n -> n.children.any { it.title == a } && n.children.any { it.title == b } }
        return wheel("11", "13") to wheel("29", "31")
    }
    private fun hours() = nodeSaying("wheel ").title!!.split(" ")[1].toInt()

    @Test fun driveScrollMovesTheWheelByExactlyThePitches() {
        val (w, _) = wheels()
        val pitch = w.rect[3] / 3.0 // NumberPicker shows three values
        val h = Hands(s, fixtureT)
        var want = 12
        for (k in 1..3) for (sign in listOf(1, -1)) {
            act(h, Gesture.Scroll(w.cx(), w.cy(), 0, (sign * k * pitch).toInt()), Mode.Drive)
            want += sign * k
            waitFor("wheel $want", 3_000) { hours().takeIf { it == want } }
            Thread.sleep(500) // settled, not passing through
            val got = hours()
            assertEquals("scroll by ${sign * k} pitch(es)", want, got)
            Log.i(TAG, "verify: wheel scroll by ${sign * k} pitch(es) of ${pitch.toInt()} px, hours now $got")
        }
        Thread.sleep(1000)
        assertEquals("the wheel kept rolling", 12, hours())
        // A tap on the neighbouring value below the middle moves one step.
        act(h, Gesture.Tap(w.cx(), w.cy() + pitch), Mode.Drive)
        waitFor("wheel 13", 3_000) { hours().takeIf { it == 13 } }
        act(h, Gesture.Tap(w.cx(), w.cy() - pitch), Mode.Drive)
        waitFor("wheel 12", 3_000) { hours().takeIf { it == 12 } }
    }

    @Test fun driveScrollLongerThanTheWheelStillMovesIt() {
        val (w, _) = wheels()
        // DY < 0: the finger goes down at the centre and moves down, well past the wheel's edge (the
        // screen has room below, so this is one stroke).
        val dy = -w.rect[3] * 2
        act(Hands(s, fixtureT), Gesture.Scroll(w.cx(), w.cy(), 0, dy), Mode.Drive)
        val got = waitFor("the wheel moved", 3_000) { hours().takeIf { it != 12 } }
        Log.i(TAG, "verify: a scroll of $dy px on a ${w.rect[3]} px wheel moved hours 12 -> $got")
    }

    // ---- phase 10 fix: strokes from the model's point ------------------------------------------

    private fun scrolled() = nodeSaying("scrolled ").title!!.removePrefix("scrolled ").trim().toInt()
    private fun display() = s.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    /** Runs a Drive scroll and logs its strokes: how many, how long each, the gaps between them. */
    private fun strokes(h: Hands, g: Gesture.Scroll, what: String): Int {
        val log = mutableListOf<Long>()
        h.strokeLog = log
        assertEquals("hid-events", act(h, g, Mode.Drive))
        h.strokeLog = null
        val n = log.size / 2
        val took = (0 until n).map { log[2 * it + 1] - log[2 * it] }
        val gaps = (1 until n).map { log[2 * it] - log[2 * it - 1] }
        Log.i(TAG, "verify: $what: $n stroke(s), each ${took} ms, gaps ${gaps} ms")
        return n
    }

    /**
     * A scroll longer than the room in front of the point, on a wheel: strokes from its centre, both
     * ways. Between strokes the wheel starts settling to the nearest value, and the next touch stops
     * it where it is, so the result is checked to one value.
     */
    @Test fun driveScrollOverlongMovesTheWheelByAboutTheValues() {
        for (sign in listOf(1, -1)) {
            val (w, _) = wheels()
            val pitch = w.rect[3] / 3.0
            val dy = sign * w.rect[3] * 2 // six values
            if (sign < 0) {
                // The screen has room below for one stroke: an edge 150 px under the wheel makes it several.
                val d = display()
                s.ownRects = listOf(Rect(d.left, w.rect[1] + w.rect[3] + 150, d.right, d.bottom))
            }
            val n = strokes(Hands(s, fixtureT), Gesture.Scroll(w.cx(), w.cy(), 0, dy), "wheel scroll of $dy px at its centre")
            s.ownRects = emptyList()
            Thread.sleep(1500) // settled
            val got = hours()
            Log.i(TAG, "verify: wheel scroll of $dy px (${dy / pitch} values) in $n strokes: hours 12 -> $got")
            assertTrue("more than one stroke: $n", n > 1)
            val moved = got - 12
            assertTrue("moved $moved for ${dy / pitch}", moved * sign > 0 && abs(moved - dy / pitch) <= 1.0)
        }
    }

    @Test fun driveScrollLongerThanTheRoomIsDoneInStrokes() {
        play()
        val h = Hands(s, fixtureT)
        val r = nodeSaying("row 4")
        val asked = 2000
        val n = strokes(h, Gesture.Scroll(r.cx(), r.cy(), 0, asked), "list scroll of $asked px")
        Thread.sleep(300)
        val y = scrolled()
        Thread.sleep(1000)
        val later = scrolled()
        Log.i(TAG, "verify: list scroll asked $asked px in $n strokes, scrolled $y px, $later px 1 s later")
        assertTrue("more than one stroke: $n", n > 1)
        assertTrue("scrolled $y for $asked", y in asked - 8..asked + 8)
        assertEquals("the list kept rolling", y, later)
    }

    @Test fun driveScrollWithAlmostNoRoomInFrontStillMoves() {
        play()
        val h = Hands(s, fixtureT)
        val r = nodeSaying("row 4")
        act(h, Gesture.Scroll(r.cx(), r.cy(), 0, 400), Mode.Drive)
        Thread.sleep(300)
        val before = scrolled()
        // The edge of what may be touched 10 px below the point, the way the finger heads (DY < 0: down).
        val d = display()
        s.ownRects = listOf(Rect(d.left, r.cy().toInt() + 10, d.right, d.bottom))
        val n = strokes(h, Gesture.Scroll(r.cx(), r.cy(), 0, -300), "list scroll of -300 px, 10 px of room in front")
        s.ownRects = emptyList()
        Thread.sleep(300)
        val moved = before - scrolled()
        Log.i(TAG, "verify: almost no room in front: $n strokes moved the list $moved px")
        // Every stroke is the smallest one (slop + SWIPE_MIN_PX long, ending inside the scope), so the finger
        // went down within that of the point; one long stroke slid back would have moved about 300 px.
        assertEquals(Tuning.SWIPE_STROKES_MAX, n)
        assertTrue("moved $moved", moved > 0 && moved <= Tuning.SWIPE_STROKES_MAX * Tuning.SWIPE_MIN_PX + 8)
    }

    @Test fun driveScrollOfAFewPixelsIsRaisedNotRefused() {
        play()
        val h = Hands(s, fixtureT)
        val r = nodeSaying("row 4")
        act(h, Gesture.Scroll(r.cx(), r.cy(), 0, 5), Mode.Drive)
        Thread.sleep(300)
        val y = scrolled()
        Log.i(TAG, "verify: a scroll of 5 px moved the list $y px")
        assertTrue("scrolled $y", y in 1..Tuning.SWIPE_MIN_PX + 8)
        refused("bad_command") { act(h, Gesture.Scroll(r.cx(), r.cy(), 0, 0), Mode.Drive) }
    }

    /**
     * A stock NumberPicker steps one value every 300 ms once a touch in its upper or lower third has not
     * crossed the touch slop by the long-press time: a tiny scroll there must cross it well before.
     */
    @Test fun driveTinyScrollDoesNotStepTheWheel() {
        val (w, _) = wheels()
        val pitch = w.rect[3] / 3.0
        val h = Hands(s, fixtureT)
        val longPress = android.view.ViewConfiguration.getLongPressTimeout()
        for ((what, y) in listOf("lower" to w.cy() + pitch, "upper" to w.cy() - pitch)) {
            val log = mutableListOf<Long>()
            h.strokeLog = log
            act(h, Gesture.Scroll(w.cx(), y, 0, 5), Mode.Drive)
            h.strokeLog = null
            val move = log[1] - log[0] - Tuning.SWIPE_STILL_MS
            Thread.sleep(1500)
            Log.i(TAG, "verify: a scroll of 5 px in the wheel's $what third: move ~$move ms, hours ${hours()}, keyboard ${keyboardUp()}")
            assertEquals("a tiny scroll in the $what third stepped the wheel", 12, hours())
            // The whole move, and so the touch slop, is done well before the long-press time. On this emulator
            // (slop 21 px) even a 700 ms move crosses the slop at about 375 ms and the wheel does not step; at
            // density 560 (slop 28 px, as on denser phones) it stepped 12 -> 13 (README, "Device facts").
            assertTrue("the move took $move ms, the long-press time is $longPress ms", move < longPress / 2)
        }
        // One pitch from the centre (the middle third, where a long press would make the wheel ignore moves).
        act(h, Gesture.Scroll(w.cx(), w.cy(), 0, pitch.toInt()), Mode.Drive)
        waitFor("wheel 13", 3_000) { hours().takeIf { it == 13 } }
        Thread.sleep(1000)
        assertEquals(13, hours())
    }

    /**
     * Rule 7: Stop waits for a gesture's lift, so the lift never waits without end. A dispatcher that
     * takes the gesture and never answers: cancelling returns within the parts' time and the margins,
     * and the lift is sent all the same (the finger may still be down).
     */
    @Test fun rule7_aGestureTheSystemNeverAnswersDoesNotHoldUpStop() = withScope { scope ->
        val sent = java.util.concurrent.atomic.AtomicInteger()
        val silent: (android.accessibilityservice.GestureDescription, android.accessibilityservice.AccessibilityService.GestureResultCallback) -> Boolean = { _, _ -> sent.incrementAndGet(); true }
        val bound = 300 + Tuning.SWIPE_STILL_MS + 2 * Tuning.GESTURE_CALLBACK_MARGIN_MS + 500
        // Cancelled while the first part is out.
        val job = scope.launch { Finger(s, 500.0, 1000.0, dispatch = silent).use { to(500.0, 1200.0, 300, more = true); to(500.0, 1200.0, 200, more = false) } }
        Thread.sleep(100)
        val t0 = android.os.SystemClock.uptimeMillis()
        job.cancel()
        val ended = runBlocking { withTimeoutOrNull(5_000) { job.join() } } != null
        val took = android.os.SystemClock.uptimeMillis() - t0
        Log.i(TAG, "verify: Stop during a gesture never answered returned after $took ms (bound $bound)")
        assertTrue("Stop waited $took ms", ended && took <= bound)
        assertEquals("the part and its lift went out", 2, sent.get())
        // Not cancelled: a late answer is not a failure, so the part waits for it; Stop still ends that wait.
        val job2 = scope.launch { Finger(s, 500.0, 1000.0, dispatch = silent).use { to(500.0, 1200.0, 300, more = true); to(500.0, 1200.0, 200, more = false) } }
        Thread.sleep(300 + Tuning.GESTURE_CALLBACK_MARGIN_MS + 500)
        val waiting = job2.isActive
        val t1 = android.os.SystemClock.uptimeMillis()
        job2.cancel()
        val ended2 = runBlocking { withTimeoutOrNull(5_000) { job2.join() } } != null
        val took2 = android.os.SystemClock.uptimeMillis() - t1
        Log.i(TAG, "verify: a part never answered, not cancelled: still waiting $waiting; Stop then returned after $took2 ms")
        assertTrue("the part stopped waiting without Stop", waiting)
        assertTrue("Stop waited $took2 ms", ended2 && took2 <= bound)
        assertEquals("the second part and its lift went out", 4, sent.get())
    }

    /**
     * Rule 7: a finger that is down comes up when the task stops, also when the system's answer for the part
     * on its way is late (it comes on the main thread, seen busy for seconds). The part's answer is kept from
     * the finger here; the pad must still see the finger come up, and the system must report the part and the
     * lift as completed. Found in the phase 10 review: such a finger was taken as up and stayed down.
     */
    @Test fun rule7_aLateAnswerStillLiftsTheFinger() = withScope { scope ->
        play()
        val p = node { it.label == "pad" }
        val answers = Collections.synchronizedList(mutableListOf<Boolean>())
        var first = true
        val late: (android.accessibilityservice.GestureDescription, android.accessibilityservice.AccessibilityService.GestureResultCallback) -> Boolean = { g, cb ->
            val kept = first; first = false
            s.dispatchGesture(g, object : android.accessibilityservice.AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: android.accessibilityservice.GestureDescription?) { answers += true; if (!kept) cb.onCompleted(d) }
                override fun onCancelled(d: android.accessibilityservice.GestureDescription?) { answers += false; if (!kept) cb.onCancelled(d) }
            }, null)
        }
        val job = scope.launch { Finger(s, p.cx() - 150, p.cy(), dispatch = late).use { to(p.cx() + 150, p.cy(), 300, more = true) } }
        Thread.sleep(100)
        val t0 = android.os.SystemClock.uptimeMillis()
        job.cancel()
        val ended = runBlocking { withTimeoutOrNull(5_000) { job.join() } } != null
        val took = android.os.SystemClock.uptimeMillis() - t0
        Log.i(TAG, "verify: Stop during a part whose answer is late returned after $took ms; the system answered $answers")
        assertTrue("Stop waited $took ms", ended && took <= 300 + Tuning.SWIPE_STILL_MS + 2 * Tuning.GESTURE_CALLBACK_MARGIN_MS + 500)
        saw("pad: stroke") // the pad says this when a finger that moved comes up, not when the touch is cancelled
        assertEquals("the system's answers for the part and the lift", listOf(true, true), answers.toList())
    }

    // ---- Phase 11: a finger held down across lines, on the board ------------------------------

    /** The board's view on screen (left, top), its piece in the tray. */
    private fun board(): Pair<Double, Double> {
        Device.start(FIXTURE, "board")
        nodeSaying("board: tray")
        val r = node { it.label == "board" }.rect
        return r[0].toDouble() to r[1].toDouble()
    }
    // The fixture's sizes: 180 px cells, 5 x 5, a 600 px tray below, the piece drawn 200 px above the finger.
    private fun Pair<Double, Double>.tray() = first + 450 to second + 1200
    /** Where the finger goes so that the piece, drawn above it, is over cell (r, c): the offset allowed for. */
    private fun Pair<Double, Double>.cell(r: Int, c: Int) = first + (c + 0.5) * 180 to second + (r + 0.5) * 180 + 200
    private fun boardSays() = nodes().firstNotNullOfOrNull { n -> listOf(n.title, n.label, n.value).firstOrNull { it?.startsWith("board: ") == true } }

    /** A session (Drive over the whole phone, else `mode` over the fixture), its first frame taken; one line at a time. */
    private inner class Driven(scope: CoroutineScope, mode: Mode = Mode.Drive, val hands: Hands = Hands(s, if (mode == Mode.Drive) null else fixtureT), heldMaxMs: Long = Tuning.HELD_MAX_MS) {
        val brain = Brain()
        private val t = if (mode == Mode.Drive) null else fixtureT
        val session = Session(SessionConfig(brain.token, 1080, 2400, mode, t?.label, driveConsent = true, heldMaxMs = heldMaxMs), brain, Screen(s, t), Screen(s, t), hands, yes, NoStore, scope)
        private var seq = 0L
        private var k = 1.0
        private var n = 0
        init {
            runBlocking {
                session.start()
                waitFor("a frame", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
            }
            val meta = brain.of("media.frame.meta").last()
            seq = meta.getLong("seq"); k = meta.getDouble("width") / 1080
        }
        /** A point on screen as the model writes it, in the frame's pixels. */
        fun at(p: Pair<Double, Double>) = "${Math.round(p.first * k)} ${Math.round(p.second * k)}"
        /** Sends one line and waits for its result. */
        fun line(l: String): JSONObject {
            val id = "l${n++}"
            brain.commands(l, seq = seq, id = id)
            return waitFor("the result of '$l'", 10_000) { brain.results().firstOrNull { it.getString("cmd_id") == "${id}0" } }
        }
        fun ok(l: String) = line(l).also { assertTrue("'$l': $it", it.getBoolean("ok")) }
    }

    /** move, hold mouse, move (aimed with the offset allowed for), release mouse: the piece lies in the aimed cell. */
    @Test fun holdMoveReleasePutsThePieceInTheAimedCell() = withScope { scope ->
        val b = board()
        val d = Driven(scope)
        assertEquals("noop", d.ok("move ${d.at(b.tray())}").getJSONObject("observed").getString("via"))
        d.ok("hold mouse")
        saw("board: held")
        d.ok("move ${d.at(b.cell(2, 3))}")
        saw("board: over 2,3")
        d.ok("release mouse")
        saw("board: in 2,3")
        assertTrue(d.hands.held.isEmpty())
        runBlocking { d.session.close() }
    }

    /**
     * Held across lines with no release: the read-out says "over", a frame shows the piece over that
     * cell, a second move changes the cell, and only the release drops it.
     */
    @Test fun aHeldPieceShowsInAFrameAndASecondMoveChangesTheCell() {
        val b = board()
        val h = Hands(s, null)
        act(h, Gesture.Hold(b.tray().first, b.tray().second), Mode.Drive)
        act(h, Gesture.Move(b.cell(1, 1).first, b.cell(1, 1).second), Mode.Drive)
        saw("board: over 1,1")
        val (cx, cy) = b.first + 1.5 * 180 to b.second + 1.5 * 180
        val frame = Device.grabFrame(Screen(s, null))
        Log.i(TAG, "verify: a frame taken while held, ${frame.width}x${frame.height}")
        assertTrue("the piece is not in the frame over cell 1,1", Device.picture(frame).anyNear(Rect((cx - 50).toInt(), (cy - 50).toInt(), (cx + 50).toInt(), (cy + 50).toInt()), 0xFFFFA000.toInt()))
        Thread.sleep(1500)
        assertEquals("board: over 1,1", boardSays()) // still held: nothing dropped it
        act(h, Gesture.Move(b.cell(3, 0).first, b.cell(3, 0).second), Mode.Drive)
        saw("board: over 3,0")
        assertEquals(listOf("mouse_left"), h.held)
        act(h, Gesture.Release, Mode.Drive)
        saw("board: in 3,0")
    }

    /** Holds the piece over cell 2,2 through `d`, ready for the task to end. */
    private fun holdOverACell(d: Driven, b: Pair<Double, Double>) {
        d.ok("move ${d.at(b.tray())}")
        d.ok("hold mouse")
        d.ok("move ${d.at(b.cell(2, 2))}")
        saw("board: over 2,2")
    }

    /** Watches the read-out until `ms` have passed; what it said, in order, without repeats. */
    private fun watchBoard(ms: Long): List<String> {
        val seen = mutableListOf<String>()
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            boardSays()?.let { if (seen.lastOrNull() != it) seen += it }
            Thread.sleep(30)
        }
        return seen
    }

    /** Rule 7: Stop while the piece is held over a cell sends it back to the tray; it never lies in a cell. */
    @Test fun rule7_stopLetsAHeldFingerGoWhereItWentDown() = withScope { scope ->
        val b = board()
        val d = Driven(scope)
        holdOverACell(d, b)
        val t0 = android.os.SystemClock.uptimeMillis()
        runBlocking { d.session.stop() }
        val took = android.os.SystemClock.uptimeMillis() - t0
        val seen = watchBoard(2_000)
        Log.i(TAG, "verify: Stop while held returned after $took ms; the read-out said $seen")
        assertEquals("board: tray", seen.last())
        assertTrue("$seen", seen.none { it.startsWith("board: in") })
        val nack = d.brain.of("computer.input.nack").single()
        assertEquals("escape", nack.getString("scope"))
        assertEquals("mouse_left", nack.getJSONArray("released").getString(0))
        assertTrue(d.hands.held.isEmpty())
        assertTrue("Stop took $took ms", took <= Tuning.DRAG_MS + Tuning.SWIPE_STILL_MS + 2 * Tuning.GESTURE_CALLBACK_MARGIN_MS + 500)
    }

    /** Rule 7: a held finger with no line for HELD_MAX_MS (3 s here) is let go where it went down. */
    @Test fun rule7_aHeldFingerWithNoLineIsLetGoAfterHeldMax() = withScope { scope ->
        val b = board()
        val d = Driven(scope, heldMaxMs = 3_000)
        holdOverACell(d, b)
        val t0 = android.os.SystemClock.uptimeMillis()
        val nack = waitFor("the let-go", 10_000) { d.brain.of("computer.input.nack").firstOrNull() }
        val after = android.os.SystemClock.uptimeMillis() - t0
        val seen = watchBoard(1_500)
        Log.i(TAG, "verify: held with no line, let go ${after} ms after the last line ended; the read-out said $seen")
        assertEquals("board: tray", seen.last())
        assertTrue("$seen", seen.none { it.startsWith("board: in") })
        assertEquals("user-input", nack.getString("scope"))
        assertEquals("mouse_left", nack.getJSONArray("released").getString(0))
        assertTrue("let go after $after ms", after in 2_000..3_000 + Tuning.DRAG_MS + Tuning.SWIPE_STILL_MS + 2 * Tuning.GESTURE_CALLBACK_MARGIN_MS)
        runBlocking { d.session.close() }
    }

    /** Rule 7: the session closing (the app or the brain ends it) lets a held finger go where it went down. */
    @Test fun rule7_closingTheSessionLetsAHeldFingerGo() = withScope { scope ->
        val b = board()
        val d = Driven(scope)
        holdOverACell(d, b)
        runBlocking { d.session.close() }
        val seen = watchBoard(2_000)
        Log.i(TAG, "verify: the session closed while held; the read-out said $seen")
        assertEquals("board: tray", seen.last())
        assertTrue("$seen", seen.none { it.startsWith("board: in") })
        assertTrue(d.hands.held.isEmpty())
    }

    /**
     * Rule 7: the brain ending the task (its label goes back to "Listening") with the finger still down,
     * as when the phone refused the brain's own move back, lets it go there and then: silently, since
     * the brain has already forgotten the button, and not after HELD_MAX_MS.
     */
    @Test fun rule7_theTaskEndingLetsAHeldFingerGo() = withScope { scope ->
        val b = board()
        val d = Driven(scope)
        holdOverACell(d, b)
        d.brain.push("computer.label.updated", """{"label":"Listening"}""")
        val seen = watchBoard(2_500)
        Log.i(TAG, "verify: the task ended while held; the read-out said $seen")
        assertEquals("board: tray", seen.last())
        assertTrue("$seen", seen.none { it.startsWith("board: in") })
        assertTrue(d.hands.held.isEmpty())
        assertTrue("a nack for a let-go the brain asked for", d.brain.of("computer.input.nack").isEmpty())
        runBlocking { d.session.close() }
    }

    /**
     * Rule 7: Stop while a held finger's part is never answered by the system still returns in bounded time:
     * the move back and the lift each wait no longer than their own time and the margin. Nothing real is
     * dispatched here: the hold and the first move are answered at once, every later part never.
     */
    @Test fun rule7_aHeldFingerTheSystemNeverAnswersDoesNotHoldUpStop() = withScope { scope ->
        board()
        val sent = java.util.concurrent.atomic.AtomicInteger()
        val h = Hands(s, null).apply { dispatcher = { g, cb -> if (sent.incrementAndGet() <= 2) cb.onCompleted(g); true } }
        val d = Driven(scope, hands = h)
        d.ok("move ${d.at(500.0 to 1200.0)}")
        d.ok("hold mouse")
        d.ok("move ${d.at(500.0 to 900.0)}")
        d.brain.commands("move ${d.at(700.0 to 900.0)}", seq = d.brain.of("media.frame.meta").last().getLong("seq"), id = "m")
        waitFor("the move sent", 5_000) { (sent.get() == 3).takeIf { it } }
        val t0 = android.os.SystemClock.uptimeMillis()
        val stop = scope.async { d.session.stop() } // waited for apart: a let-go without bound would hang the test, not fail it
        val ended = runBlocking { withTimeoutOrNull(10_000) { stop.await() } } != null
        val took = android.os.SystemClock.uptimeMillis() - t0
        val bound = Tuning.DRAG_MS + Tuning.SWIPE_STILL_MS + 2 * Tuning.GESTURE_CALLBACK_MARGIN_MS + 500
        Log.i(TAG, "verify: Stop with a held finger never answered returned after $took ms (bound $bound), ${sent.get()} parts sent")
        assertTrue("Stop waited $took ms", ended && took <= bound)
        assertEquals("the hold, two moves, the move back and the lift went out", 5, sent.get())
        assertEquals("mouse_left", d.brain.of("computer.input.nack").single().getJSONArray("released").getString(0))
    }

    /** Any other acting line while the finger is down is refused, and the finger stays where it is. */
    @Test fun anActingLineWhileHeldIsRefused() = withScope { scope ->
        val b = board()
        val d = Driven(scope)
        holdOverACell(d, b)
        for (l in listOf("click ${d.at(b.cell(0, 0))}", "drag ${d.at(b.cell(0, 0))} ${d.at(b.cell(4, 4))}", "type \"x\"", "key back", "hold mouse")) {
            val r = d.line(l)
            assertFalse("'$l': $r", r.getBoolean("ok"))
            assertTrue("'$l': $r", r.getString("error").startsWith("bad_command"))
        }
        assertEquals("board: over 2,2", boardSays())
        d.ok("release mouse")
        saw("board: in 2,2")
        runBlocking { d.session.close() }
    }

    /** Hold is refused in Background and Guide, and Dry-run only plans it: the piece stays in the tray. */
    @Test fun holdIsRefusedInBackgroundAndGuideAndTouchesNothingInDryRun() = withScope { scope ->
        for (mode in listOf(Mode.Background, Mode.Guide, Mode.DryRun)) {
            val b = board()
            val d = Driven(scope, mode)
            d.line("move ${d.at(b.tray())}")
            val hold = d.line("hold mouse")
            d.line("move ${d.at(b.cell(1, 1))}")
            val release = d.line("release mouse")
            Log.i(TAG, "verify: $mode: hold mouse -> $hold")
            if (mode == Mode.DryRun) assertEquals("dry-run", hold.getJSONObject("observed").getString("via"))
            else assertFalse("$mode: $hold", hold.getBoolean("ok"))
            if (mode != Mode.DryRun) assertFalse("$mode: $release", release.getBoolean("ok") && release.getJSONObject("observed").getString("via") != "noop")
            Thread.sleep(500)
            assertEquals("$mode", "board: tray", boardSays())
            assertTrue(d.hands.held.isEmpty())
            runBlocking { d.session.close() }
        }
        refused("bad_command") { act(Hands(s, fixtureT), Gesture.Hold(500.0, 1000.0), Mode.Background) }
    }

    /** A move whose path crosses what the model may not touch is refused, and the finger stays down where it was. */
    @Test fun aMoveWhosePathLeavesTheScopeIsRefusedAndTheFingerStays() {
        val b = board()
        val h = Hands(s, null)
        act(h, Gesture.Hold(b.tray().first, b.tray().second), Mode.Drive)
        act(h, Gesture.Move(b.cell(3, 1).first, b.cell(3, 1).second), Mode.Drive)
        saw("board: over 3,1")
        // An own window across the way to the right-hand column (tall: the system places it lower by the status bar).
        val (x3, y3) = b.cell(3, 3)
        overlays += Device.addOverlay(s, Rect((x3 - 130).toInt(), (y3 - 400).toInt(), (x3 - 70).toInt(), (y3 + 400).toInt()), 0xFF00FF00.toInt())
        waitFor("overlay listed", 5_000) { s.readWindows()?.any { it.pkg == s.packageName }?.takeIf { it } }
        refused("off_target_window") { act(h, Gesture.Move(x3, y3), Mode.Drive) }
        refused("off_target_window") { act(h, Gesture.Move(b.first + 450, 5_000.0), Mode.Drive) }
        Thread.sleep(500)
        assertEquals("board: over 3,1", boardSays())
        assertEquals(listOf("mouse_left"), h.held)
        act(h, Gesture.Release, Mode.Drive)
        saw("board: in 3,1")
    }

    /** Rule 5: `hold mouse` aimed at the bubble (and at an own window) is refused, and nothing goes down. */
    @Test fun rule5_aHoldOnTheBubbleIsRefused() {
        board()
        val ov = s.overlay!!
        try {
            Device.onMain { ov.showBubble(true) }
            val r = waitFor("the bubble", 5_000) {
                var at: Rect? = null
                Device.onMain { at = IntArray(2).also(ov.bubble.root::getLocationOnScreen).let { Rect(it[0], it[1], it[0] + ov.bubble.root.width, it[1] + ov.bubble.root.height) } }
                at?.takeIf { !it.isEmpty && s.ownRects.any { o -> o.contains(it) } }
            }
            val h = Hands(s, null)
            refused("off_target_window") { act(h, Gesture.Hold(r.exactCenterX().toDouble(), r.exactCenterY().toDouble()), Mode.Drive) }
            assertTrue(h.held.isEmpty())
        } finally {
            Device.onMain { ov.showBubble(false) }
            s.ownRects = emptyList()
        }
    }

    /**
     * Rule 11: with the screen off a held finger counts as up and nothing is dispatched, not even its let-go;
     * when the screen is usable again the finger is sent back where it went down, dropping nothing.
     */
    @Test fun rule11_screenOffWhileHeldDispatchesNothingAndCountsTheFingerUp() {
        val b = board()
        val sent = java.util.concurrent.atomic.AtomicInteger()
        val h = Hands(s, null).apply { dispatcher = { g, cb -> sent.incrementAndGet(); s.dispatchGesture(g, cb, null) } }
        act(h, Gesture.Hold(b.tray().first, b.tray().second), Mode.Drive)
        act(h, Gesture.Move(b.cell(1, 2).first, b.cell(1, 2).second), Mode.Drive)
        saw("board: over 1,2")
        val before = sent.get()
        try {
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!s.screenUsable()).takeIf { it } }
            assertEquals(listOf("mouse_left"), runBlocking { h.letGo() }) // the task stopping now
            assertTrue("still counted down", h.held.isEmpty())
            act(h, Gesture.Hold(b.tray().first, b.tray().second), Mode.Drive).let { fail("held with the screen off: $it") }
        } catch (e: DeviceError) {
            assertEquals(SCREEN_OFF, e.error)
            assertEquals("dispatched with the screen off", before, sent.get())
        } finally {
            awake()
        }
        // Off a moment only, the system has not cancelled the touch: the piece is still held. Once the screen is
        // usable the next let-go (or line) sends the finger back.
        val back = boardSays()
        assertEquals(emptyList<String>(), runBlocking { h.letGo() })
        val seen = watchBoard(2_000)
        Log.i(TAG, "verify: screen off a moment while held: the read-out said '$back' when it came on; after the let-go $seen")
        assertEquals("board: tray", seen.last())
        assertTrue("$seen", seen.none { it.startsWith("board: in") })
        assertTrue(sent.get() > before)
    }

    @Test fun backgroundScrollMovesTheWheelByOne() {
        val (w, _) = wheels()
        act(Hands(s, fixtureT), Gesture.Scroll(w.cx(), w.cy(), 0, w.rect[3] / 3), Mode.Background)
        waitFor("wheel 13", 3_000) { hours().takeIf { it == 13 } }
        Thread.sleep(1000)
        Log.i(TAG, "verify: Background scroll on the hours wheel, 12 -> ${hours()}")
        assertEquals(13, hours())
    }

    @Test fun aGestureInPartsIsOneUnbrokenTouch() {
        play()
        val p = node { it.label == "pad" }
        val x = p.cx() - 100; val y = p.cy() - 100
        val r = runBlocking {
            Finger(s, x, y).use {
                to(x, y + 200, 300, more = true) // down, then straight down
                to(x, y + 200, 200, more = true) // still: the pointer stays down
                to(x + 200, y + 200, 300, more = false) // then right, and up
            }
        }
        assertEquals("hid-events", r)
        // One touch from the first DOWN to the last UP: two touches would say "stroke 200 0" (or "tap").
        val said = nodeSaying("pad: stroke").title!!
        Log.i(TAG, "verify: three parts down, still, right -> '$said'")
        val (dx, dy) = said.removePrefix("pad: stroke ").split(" ").map { it.trim().toFloat() }
        assertTrue(said, dx in 190f..210f && dy in 190f..210f)
    }

    @Test fun aFingerLiftsWhenTheScreenGoesOffBetweenParts() {
        play()
        val p = node { it.label == "pad" }
        val x = p.cx() - 100; val y = p.cy() - 100
        val f = Finger(s, x, y)
        val e = runCatching {
            runBlocking {
                f.use {
                    to(x, y + 200, 300, more = true)
                    shell("input keyevent KEYCODE_SLEEP")
                    waitFor("screen off", 5_000) { (!s.screenUsable()).takeIf { it } }
                    to(x + 200, y + 200, 300, more = false)
                }
            }
        }.exceptionOrNull()
        Log.i(TAG, "verify: screen off between parts -> $e")
        assertTrue("$e", e is UserInterrupted || e is DeviceError && e.error == SCREEN_OFF)
        awake()
        // Nothing is left down: a fresh tap reads as a tap.
        play()
        act(Hands(s, fixtureT), Gesture.Tap(p.cx(), p.cy()), Mode.Drive)
        saw("pad: tap")
    }

    @Test fun backgroundPadAndList() {
        play()
        val h = Hands(s, fixtureT)
        val p = node { it.label == "pad" }
        act(h, Gesture.Tap(p.cx(), p.cy()), Mode.Background); saw("pad: click 1")
        act(h, Gesture.DoubleTap(p.cx(), p.cy()), Mode.Background); saw("pad: click 3")
        act(h, Gesture.LongPress(p.cx(), p.cy()), Mode.Background); saw("pad: long click")
        val r = nodeSaying("row 4")
        assertEquals("ax-press", act(h, Gesture.Scroll(r.cx(), r.cy(), 0, 300), Mode.Background))
        waitFor("list scrolled", 5_000) { nodeSaying("scrolled ").title!!.endsWith(" 0").not().takeIf { it } }
        // The label above the pad takes no click: nothing under the point does.
        val said = nodeSaying("pad: ")
        refused("off_target_element") { act(h, Gesture.Tap(said.cx(), said.cy()), Mode.Background) }
    }

    @Test fun pressBackLeavesTheSecondScreen() {
        default()
        shell("am start -W -n $FIXTURE/freefall.fixture.FixtureActivity --ez second true -d freefall://second") // other data: a new activity, not the old task brought up
        saw("Second screen")
        waitFor("second screen focused", 5_000) { s.windows.firstOrNull { it.isFocused }?.root?.let { r -> Device.flatten(readTree(r, FIXTURE, mutableListOf())).any { it.says("Second screen") } }?.takeIf { it } }
        assertEquals("pid-events", act(Hands(s, fixtureT), Gesture.PressKey(Key.Back), Mode.Drive))
        waitFor("first screen back", 10_000) { nodes().takeIf { ns -> ns.none { it.says("Second screen") } && ns.any { it.title.equals("Search", ignoreCase = true) } } }
    }

    @Test fun pressReturnRunsTheEditorAction() {
        play()
        val h = Hands(s, fixtureT)
        val f = field()
        act(h, Gesture.Tap(f.cx(), f.cy()), Mode.Drive)
        assertEquals("ax-confirm", act(h, Gesture.PressKey(Key.Return), Mode.Drive))
        saw("editor search")
    }

    /**
     * The keyboard's window is on screen. `mInputShown=true` alone says that showing it was asked for:
     * the keyboard takes Back only once its window is shown, and a Back pressed before that goes to the app.
     */
    private fun keyboardUp() = shell("dumpsys input_method").contains("mInputShown=true") &&
        s.readWindows().orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.bounds.height() > 300 }

    /** What Back does while the keyboard is up (README, "Device facts"). */
    @Test fun backWithTheKeyboardUp() {
        play()
        val h = Hands(s, fixtureT)
        val f = field()
        act(h, Gesture.Tap(f.cx(), f.cy()), Mode.Drive)
        val up = runCatching { waitFor("keyboard up", 5_000) { keyboardUp().takeIf { it } } }.isSuccess
        assertEquals("pid-events", act(h, Gesture.PressKey(Key.Back), Mode.Drive))
        Thread.sleep(1000)
        val still = shows("pad: none")
        Log.i(TAG, "verify: keyboard up before Back: $up; after Back: keyboard up ${keyboardUp()}, play screen still there $still")
        if (up) assertTrue("Back with the keyboard up left the screen", still && !keyboardUp())
    }

    @Test fun deleteDeletes() {
        play()
        val h = Hands(s, fixtureT)
        val f = field()
        // Focus through the node: the cursor goes to the end of "abc".
        runBlocking { Screen(s, fixtureT).act(f, AxAction.Focus, null) }
        Log.i(TAG, "verify: typing with the keyboard ${if (keyboardUp()) "up" else "hidden"}")
        assertEquals("ax-insert", act(h, Gesture.TypeText("Z"), Mode.Background))
        waitFor("Z typed", 5_000) { field().value?.takeIf { it.contains("Z") } }
        assertEquals("pid-events", act(h, Gesture.PressKey(Key.Delete), Mode.Background))
        assertEquals("abc", waitFor("Z deleted", 5_000) { field().value?.takeIf { !it.contains("Z") } })
    }

    @Test fun openBringsTheAppToTheFront() {
        // Home first, and seen to have happened: only then does the fixture in front show that `open` did it.
        fun away() { Device.home(); waitFor("the fixture out of the front", 10_000) { s.frontTarget()?.takeIf { it.pkg != FIXTURE } } }
        away()
        val h = Hands(s, null)
        assertEquals("workspace", act(h, Gesture.Open("fixture"), Mode.Drive))
        waitFor("fixture in front", 10_000) { s.frontTarget()?.takeIf { it.pkg == FIXTURE } }
        refused("open_not_found") { act(h, Gesture.Open("No Such App"), Mode.Drive) }
        // This app's own activities never open: its label is not found.
        val own = s.packageManager.getApplicationLabel(s.applicationInfo).toString()
        refused("open_not_found") { act(h, Gesture.Open(own), Mode.Drive) }
        // This app scope: only the target opens.
        refused("off_target_app") { act(Hands(s, Target("x.y", "X")), Gesture.Open("fixture"), Mode.Background) }
        refused("open_not_found") { act(Hands(s, Target("x.y", "X")), Gesture.Open("x"), Mode.Background) }
        away()
        assertEquals("workspace", act(Hands(s, fixtureT), Gesture.Open("fixture"), Mode.Background))
        waitFor("fixture in front again", 10_000) { s.frontTarget()?.takeIf { it.pkg == FIXTURE } }
        // This app: the target is found by its package, so the name only has to be the session's target name.
        away()
        assertEquals("workspace", act(Hands(s, Target(FIXTURE, "Another name")), Gesture.Open("another name"), Mode.Background))
        waitFor("fixture in front by its package", 10_000) { s.frontTarget()?.takeIf { it.pkg == FIXTURE } }
        refused("off_target_app") { act(Hands(s, fixtureT), Gesture.Open("https://example.org"), Mode.Background) }
    }

    /** No link is opened on the emulator: only the refusals and the intent built. */
    @Test fun openLinksAreHttpOnly() {
        val i = viewIntent("https://example.org/a")
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals("https", i.data!!.scheme)
        assertTrue(i.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        for (bad in listOf("javascript:alert(1)", "file:///sdcard/x", "intent://x#Intent;end", "content://x/y", "ftp://example.org", "http://"))
            refused("bad_command") { viewIntent(bad) }
    }

    @Test fun touchesOutsideTheScopeAndOddValuesAreRefused() {
        default()
        val h = Hands(s, null)
        refused("off_target_window") { act(h, Gesture.Tap(-5.0, 100.0), Mode.Drive) }
        refused("off_target_window") { act(h, Gesture.Drag(500.0, 500.0, 500.0, 5000.0), Mode.Drive) }
        refused("bad_command") { act(h, Gesture.Tap(500.0, 500.0), Mode.DryRun) }
        refused("off_target_app") { act(Hands(s, fixtureT), Gesture.PressKey(Key.Home), Mode.Drive) }
    }

    // ---- the touch guard: a real touch ends a gesture --------------------------------------

    /**
     * Needs a real touch, which the device side cannot make: `input` from the shell does not cancel a
     * dispatched gesture (README, "Device facts"). Run with the instrumentation argument `realtouch=true`
     * while the PC taps the screen through the emulator console (`adb emu event mouse ...`); skipped otherwise.
     *
     * For Android 15 and older only. On Android 16 (the test emulator) the system no longer cancels a
     * dispatched gesture for the service when the user touches the screen, so no nack comes and this
     * fails there by design (README, "Device facts", "A finger held down": the phase 11 review's probe).
     */
    @Test fun realTouchCancelsAGestureAndNacks() = withScope { scope ->
        org.junit.Assume.assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("realtouch") == "true")
        default()
        val brain = Brain()
        val session = Session(SessionConfig(brain.token, 1080, 2400, Mode.Drive, driveConsent = true), brain, Screen(s, null), Screen(s, null), Hands(s, null), yes, NoStore, scope)
        runBlocking {
            session.start()
            waitFor("a frame", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
            val meta = brain.of("media.frame.meta").last()
            val k = meta.getDouble("width") / 1080
            // 0.6 s strokes over the fixture, one after the other, until a real touch cancels one.
            val end = System.currentTimeMillis() + 60_000
            var i = 0
            while (brain.of("computer.input.nack").isEmpty() && System.currentTimeMillis() < end) {
                brain.commands("drag ${(200 * k).toInt()} ${(600 * k).toInt()} ${(900 * k).toInt()} ${(700 * k).toInt()}", seq = meta.getLong("seq"), id = "d${i++}")
                waitFor("an answer", 5_000) { (brain.of("computer.input.nack").size + brain.results().size).takeIf { it >= i } }
            }
        }
        val nack = brain.of("computer.input.nack").firstOrNull()
        assertTrue("no nack in ${brain.results().size} strokes", nack != null)
        assertEquals("user-input", nack!!.getString("scope"))
        Log.i(TAG, "verify: a real touch during a dispatched stroke gave onCancelled and $nack")
    }

    // ---- Dry-run and Guide change nothing ----------------------------------------------------

    @Test fun dryRunAndGuideLeaveTheFixtureUnchanged() = withScope { scope ->
        for (mode in listOf(Mode.DryRun, Mode.Guide)) {
            val t = default()
            val brain = Brain()
            val sc = Screen(s, t)
            val session = Session(SessionConfig(brain.token, 1080, 2400, mode, t.label), brain, sc, sc, Hands(s, t), yes, NoStore, scope)
            runBlocking {
                session.start()
                waitFor("a frame", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
                val seq = brain.of("media.frame.meta").last().getLong("seq")
                val tid = brain.of("ax.elements").last().getString("table")
                brain.push("computer.commands", """{"cmds":[{"cmd_id":"a","line":"type #1 \"Jev\"","seq":$seq,"element":{"table":"$tid","n":1}},{"cmd_id":"b","line":"press #2","seq":$seq,"element":{"table":"$tid","n":2}},{"cmd_id":"c","line":"click 300 600","seq":$seq}]}""")
                waitFor("three results", 10_000) { brain.results().takeIf { it.size == 3 } }
                session.close()
            }
            // Dry-run answers each with its plan; Guide refuses each.
            if (mode == Mode.DryRun) assertTrue("$mode: ${brain.results()}", brain.results().all { it.optBoolean("ok") && it.getJSONObject("observed").getString("via") == "dry-run" })
            else assertTrue("$mode: ${brain.results()}", brain.results().none { it.optBoolean("ok") })
            Thread.sleep(500)
            assertFalse("$mode changed the fixture", shows("Results for"))
            assertNull(query().value)
        }
    }

    // ---- rules ---------------------------------------------------------------------------

    @Test fun rule5_tapOnOwnWindowIsRefused() {
        val t = default()
        val r = Rect(100, 600, 700, 1000)
        overlays += Device.addOverlay(s, r, 0xFF00FF00.toInt())
        waitFor("overlay listed", 5_000) { s.readWindows()?.any { it.pkg == s.packageName }?.takeIf { it } }
        refused("off_target_window") { act(Hands(s, null), Gesture.Tap(400.0, 800.0), Mode.Drive) }
        refused("off_target_window") { act(Hands(s, t), Gesture.Tap(400.0, 800.0), Mode.Background) }
        refused("off_target_window") { act(Hands(s, null), Gesture.Drag(400.0, 1500.0, 400.0, 400.0), Mode.Drive) }
        // An own widget not yet in the window list: its rectangle alone keeps touches off it.
        s.ownRects = listOf(Rect(0, 1500, 1080, 1700))
        refused("off_target_window") { act(Hands(s, null), Gesture.Tap(400.0, 1600.0), Mode.Drive) }
    }

    @Test fun rule5_textIsNotTypedIntoOwnEditor() {
        default()
        lateinit var edit: EditText
        Device.onMain {
            edit = EditText(s).apply { hint = "own" }
            val lp = WindowManager.LayoutParams(800, 200, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, 0, android.graphics.PixelFormat.OPAQUE)
                .apply { gravity = android.view.Gravity.TOP or android.view.Gravity.START; x = 100; y = 300 }
            s.getSystemService(WindowManager::class.java).addView(edit, lp)
        }
        overlays += edit
        Device.onMain { edit.requestFocus() }
        waitFor("own editor focused", 5_000) { edit.hasFocus().takeIf { it } }
        Thread.sleep(500)
        val connected = runBlocking { kotlinx.coroutines.withContext(Dispatchers.Main) { s.inputMethod?.currentInputConnection != null } }
        Log.i(TAG, "own overlay editor focused: input connection ${if (connected) "present" else "absent"}")
        val h = Hands(s, null)
        refused("off_target_window") { act(h, Gesture.TypeText("x"), Mode.Drive) }
        refused("off_target_window") { act(h, Gesture.PressKey(Key.Return), Mode.Drive) }
        refused("off_target_window") { act(h, Gesture.PressKey(Key.Delete), Mode.Drive) }
        refused("off_target_window") { act(h, Gesture.PressKey(Key.Back), Mode.Drive) }
        var text = "?"
        Device.onMain { text = edit.text.toString() }
        assertEquals("", text)
    }

    @Test fun rule10_tapOnCoverIsRefusedInThisAppScope() {
        val t = default()
        Device.start(COVER)
        waitFor("cover over the fixture", 20_000) { s.readWindows()?.takeIf { ws -> ws.any { it.pkg == COVER } && ws.any { it.pkg == FIXTURE } } }
        val h = Hands(s, t)
        val x = COVER_RECT.exactCenterX().toDouble()
        val y = COVER_RECT.exactCenterY().toDouble()
        refused("off_target_window") { act(h, Gesture.Tap(x, y), Mode.Drive) }
        refused("off_target_window") { act(h, Gesture.Tap(x, y), Mode.Background) }
        refused("off_target_window") { act(h, Gesture.Drag(100.0, y, x, y), Mode.Drive) }
        // An element line on a node of the cover (core's re-check aside): refused here too.
        val coverNode = waitFor("cover nodes", 5_000) { Device.treeOf(s, Target(COVER, "Cover")).firstOrNull() }
        refused("off_target_window") { runBlocking { Screen(s, t).act(coverNode, AxAction.Press, null) } }
        // The cover's window has the focus: back is not the target's to press.
        refused("off_target_window") { act(h, Gesture.PressKey(Key.Back), Mode.Drive) }
    }

    /** Whole phone: an element line acts in any app, and never on this app's own windows, however the node came in. */
    @Test fun rule5_wholePhoneActsOnElementsButNotOnOwnOnes() {
        default()
        val sc = Screen(s, null)
        assertEquals("ax-value", runBlocking { sc.act(query(), AxAction.Insert, "Jev") })
        assertEquals("ax-press", runBlocking { sc.act(search(), AxAction.Press, null) })
        saw("Results for Jev")
        overlays += Device.addOverlay(s, Rect(100, 1200, 500, 1500), 0xFF00FF00.toInt())
        val own = waitFor("own window listed", 5_000) { s.readWindows()?.firstOrNull { it.pkg == s.packageName }?.root }
        refused("off_target_window") { runBlocking { sc.act(readTree(own, null, mutableListOf()), AxAction.Press, null) } }
    }

    @Test fun rule10_keysAndTextGoOnlyToTheTargetsEditor() {
        default()
        val q = query()
        act(Hands(s, null), Gesture.Tap(q.cx(), q.cy()), Mode.Drive)
        val other = Hands(s, Target("some.other.app", "Other"))
        refused("off_target_window") { act(other, Gesture.TypeText("x"), Mode.Background) }
        refused("off_target_window") { act(other, Gesture.PressKey(Key.Return), Mode.Background) }
        refused("off_target_window") { act(other, Gesture.PressKey(Key.Delete), Mode.Background) }
        refused("off_target_window") { act(other, Gesture.PressKey(Key.Back), Mode.Background) }
        assertNull(query().value)
        // The fixture's own editor does take it (and with the keyboard hidden: see README).
        assertEquals("ax-insert", act(Hands(s, fixtureT), Gesture.TypeText("ok"), Mode.Background))
    }

    @Test fun rule11_screenOffGivesNoFrameAndNoAction() {
        val t = default()
        val sc = Screen(s, t)
        val q = query()
        try {
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!s.getSystemService(PowerManager::class.java).isInteractive).takeIf { it } }
            assertNull(runBlocking { sc.grab() })
            refused("bad_command") { act(Hands(s, t), Gesture.Tap(q.cx(), q.cy()), Mode.Background) }
            refused("bad_command") { act(Hands(s, null), Gesture.Tap(q.cx(), q.cy()), Mode.Drive) }
            refused("bad_command") { act(Hands(s, t), Gesture.TypeText("x"), Mode.Background) }
            refused("bad_command") { runBlocking { sc.act(q, AxAction.Insert, "x") } }
            assertTrue(runCatching { runBlocking { sc.tree() } }.isFailure)
        } finally {
            awake()
        }
        assertNull(query().value)
    }

    /** Rule 11, the other half: the screen is on and the lock screen shows. The emulator's lock screen is off: on for this test only. */
    @Test fun rule11_lockedGivesNoFrameAndNoAction() {
        val t = default()
        val sc = Screen(s, t)
        val q = query()
        val power = s.getSystemService(PowerManager::class.java)
        try {
            shell("locksettings set-disabled false")
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!power.isInteractive).takeIf { it } }
            shell("input keyevent KEYCODE_WAKEUP")
            waitFor("screen on and locked", 10_000) { (power.isInteractive && s.getSystemService(KeyguardManager::class.java).isKeyguardLocked).takeIf { it } }
            // Whole phone first: in This app scope the covered target gives no frame anyway.
            assertNull(runBlocking { Screen(s, null).grab() })
            assertNull(runBlocking { sc.grab() })
            refused("bad_command") { act(Hands(s, null), Gesture.Tap(q.cx(), q.cy()), Mode.Drive) }
            refused("bad_command") { act(Hands(s, null), Gesture.PressKey(Key.Back), Mode.Drive) }
            refused("bad_command") { act(Hands(s, t), Gesture.Tap(q.cx(), q.cy()), Mode.Background) }
            refused("bad_command") { act(Hands(s, t), Gesture.TypeText("x"), Mode.Background) }
            refused("bad_command") { runBlocking { sc.act(q, AxAction.Insert, "x") } }
            assertTrue(runCatching { runBlocking { sc.tree() } }.isFailure)
        } finally {
            shell("locksettings set-disabled true")
            awake()
        }
        assertNull(query().value)
    }

    // ---- end to end, with the embedded brain -----------------------------------------------

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun brainConfig(provider: String) = JSONObject()
        .put("provider", provider).put("decider", "fake")
        .put("data_dir", ctx.cacheDir.resolve("brain-test").path).toString()

    private inner class Seen : Hooks {
        val labels: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val says: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val states: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun label(label: String, detail: String?) { labels += label }
        override fun say(text: String) { says += text }
        override fun task(update: TaskUpdated) { states += update.state }
        val errors: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val closed: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun error(code: String, message: String) { errors += "$code: $message" }
        override fun closed(reason: String) { closed += reason }
        override suspend fun consent(all: List<String>, new: List<String>) = true
    }

    private fun scripted(script: String, block: () -> Unit) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(ctx))
        val file = ctx.cacheDir.resolve("fake-script.txt").apply { writeText(script) }
        val env = Python.getInstance().getModule("os")["environ"]!!
        env.callAttr("__setitem__", "FREEFALL_FAKE_SCRIPT_FILE", file.path)
        try {
            block()
        } finally {
            env.callAttr("pop", "FREEFALL_FAKE_SCRIPT_FILE", null)
            file.delete()
        }
    }

    @Test fun endToEndDryRunDemoChangesNothing() {
        default()
        val seen = Seen()
        s.hooks = seen
        s.brainConfig = brainConfig("fake:demo")
        runBlocking { s.task("search for Jev", Mode.DryRun, thisApp = true) }
        waitFor("task done", 30_000) { seen.states.takeIf { "done" in it } }
        assertTrue("no say: ${seen.labels}", seen.says.isNotEmpty())
        assertFalse(shows("Results for"))
        assertNull(query().value)
    }

    @Test fun endToEndBackgroundScriptedFindsJev() = scripted("type #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        default()
        val seen = Seen()
        s.hooks = seen
        s.brainConfig = brainConfig("fake:script")
        runBlocking { s.task("search for Jev", Mode.Background, thisApp = true) }
        saw("Results for Jev", 30_000)
        waitFor("task done", 30_000) { seen.states.takeIf { "done" in it } }.let {}
    }

    @Test fun endToEndStopDuringWait() = scripted("wait 4000\ntype #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        default()
        val seen = Seen()
        s.hooks = seen
        s.brainConfig = brainConfig("fake:script")
        runBlocking {
            s.task("search for Jev", Mode.Background, thisApp = true)
            waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
            delay(500)
            s.stop()
        }
        waitFor("Paused", 10_000) { seen.labels.takeIf { "Paused" in it } }
        Thread.sleep(5_000)
        assertNull("a command acted after Stop", query().value)
        assertFalse(shows("Results for"))
    }

    // ---- the service around a task ---------------------------------------------------------

    /**
     * A task given when no picture of the screen can be made is refused, and the refusal says why. Its
     * text does not go to the brain, which could only answer "needs Screen Recording", the Mac's words.
     */
    @Test fun aTaskWithNoPictureIsRefusedWithTheReason() {
        default()
        val seen = Seen()
        s.hooks = seen
        s.brainConfig = brainConfig("fake:demo")
        try {
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("screen off", 10_000) { (!s.getSystemService(PowerManager::class.java).isInteractive).takeIf { it } }
            val e = runCatching { runBlocking { s.task("search for Jev", Mode.DryRun) } }.exceptionOrNull()
            assertTrue("$e", e is IllegalStateException)
            assertEquals("No picture of the screen: the phone is locked or its screen is off.", e!!.message)
        } finally {
            awake()
        }
        Thread.sleep(3_000)
        assertTrue("the brain got the text: ${seen.states} ${seen.says} ${seen.errors}", seen.states.isEmpty() && seen.says.isEmpty() && seen.errors.isEmpty())
        // With a picture, the same session takes the task.
        default()
        runBlocking { s.task("search for Jev", Mode.DryRun) }
        waitFor("task done", 30_000) { seen.states.takeIf { "done" in it } }
    }

    /** Turned off, the service ends its session and takes no task; turned on again, the next task runs (the brain is one per process). */
    @Test fun taskAfterTheServiceWasOffAndOn() {
        default()
        val seen = Seen()
        s.hooks = seen
        s.brainConfig = brainConfig("fake:demo")
        runBlocking { s.task("search for Jev", Mode.DryRun, thisApp = true) }
        waitFor("task done", 30_000) { seen.states.takeIf { "done" in it } }
        val old = s
        Device.restoreSettings() // off, with its session open
        waitFor("the service off", 10_000) { (FreefallService.connected.value == null).takeIf { it } }
        waitFor("the old session closed", 10_000) { seen.closed.takeIf { it.isNotEmpty() } }
        assertTrue("a task on a service that is off", runCatching { runBlocking { old.task("again") } }.exceptionOrNull() is IllegalStateException)
        s = Device.service()
        assertNotSame(old, s)
        val again = Seen()
        s.hooks = again
        s.brainConfig = brainConfig("fake:demo")
        default()
        runBlocking { s.task("search for Jev", Mode.DryRun, thisApp = true) }
        waitFor("second task done", 30_000) { again.states.takeIf { "done" in it } }
    }

    /** A task in another mode while one runs: the first ends, the new session gets its own frames. */
    @Test fun aNewSessionWhileATaskRunsGetsFrames() = scripted("wait 4000\n---\ndone \"first\"") {
        default()
        val first = Seen()
        s.hooks = first
        s.brainConfig = brainConfig("fake:script")
        runBlocking { s.task("first", Mode.Background, thisApp = true) }
        waitFor("working", 20_000) { first.labels.takeIf { "Working" in it } }
        ctx.cacheDir.resolve("fake-script.txt").writeText("done \"second\"")
        val second = Seen()
        s.hooks = second
        runBlocking { s.task("second", Mode.DryRun, thisApp = true) }
        waitFor("second task done", 30_000) { second.states.takeIf { "done" in it } }
        // A task that got no frames is done too, but with an error before it.
        assertEquals("the second task ran", emptyList<String>(), second.errors.toList())
        // Hooks are read when they are called: the first session's end goes to the hooks set by then.
        assertEquals(listOf("closed by the client"), second.closed.toList())
    }

    /** A text the brain refuses as busy changes nothing: frames still end when the running task does. */
    @Test fun aRefusedTextDoesNotKeepFramesComing() = scripted("wait 3000\ndone \"first\"") {
        default()
        val seen = Seen()
        s.hooks = seen
        s.brainConfig = brainConfig("fake:script")
        runBlocking {
            s.task("first", Mode.Background, thisApp = true)
            waitFor("working", 20_000) { seen.labels.takeIf { "Working" in it } }
            s.task("second", Mode.Background, thisApp = true)
        }
        waitFor("the second text refused", 10_000) { seen.errors.takeIf { it.isNotEmpty() } }
        waitFor("task done", 30_000) { seen.states.takeIf { "done" in it } }
        assertEquals("one task ran: ${seen.states}", 1, seen.states.count { it == "done" })
        Thread.sleep(Tuning.IDLE_GRACE_MS + 1_500)
        val shots = s.screenshots.get()
        Thread.sleep(3_000)
        assertEquals("screenshots with no task running", shots, s.screenshots.get())
    }

    /** A task call cancelled while the user is asked for consent leaves no session open. */
    @Test fun cancellingATaskWhileConsentIsAskedClosesTheSession() {
        default()
        val asked = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<String>()
        s.hooks = object : Hooks {
            override suspend fun consent(all: List<String>, new: List<String>): Boolean { asked.complete(Unit); awaitCancellation() }
            override fun closed(reason: String) { closed.complete(reason) }
        }
        s.brainConfig = brainConfig("fake:demo")
        runBlocking {
            val call = launch(Dispatchers.Default) { s.task("search for Jev") }
            withTimeout(30_000) { asked.await() }
            call.cancelAndJoin()
            assertEquals("closed by the client", withTimeout(5_000) { closed.await() })
        }
    }

    // ---- a scripted brain -----------------------------------------------------------------

    private val yes = object : Hooks { override suspend fun consent(all: List<String>, new: List<String>) = true }

    private object NoStore : ConsentStore {
        override fun accepted(): Set<String>? = null
        override fun remember(names: Set<String>) {}
    }

    private fun withScope(block: (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(scope) } finally { scope.cancel() }
    }
}
