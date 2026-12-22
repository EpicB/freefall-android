package freefall.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import freefall.android.Device.COVER
import freefall.android.Device.COVER_COLOR
import freefall.android.Device.FIXTURE
import freefall.android.Device.FIXTURE_COLOR
import freefall.android.Device.PASSWORD_COLOR
import freefall.android.Device.REVEALED
import freefall.android.Device.flatten
import freefall.android.Device.grabFrame
import freefall.android.Device.picture
import freefall.android.Device.waitFor
import freefall.core.AxNode
import freefall.core.ConsentStore
import freefall.core.DeviceError
import freefall.core.Frame
import freefall.core.Gesture
import freefall.core.Hooks
import freefall.core.Incoming
import freefall.core.Input
import freefall.core.Mapping
import freefall.core.Mode
import freefall.core.OWNER_BRAIN_ROLE
import freefall.core.Owner
import freefall.core.Session
import freefall.core.SessionConfig
import freefall.core.SessionRefused
import freefall.core.Transport
import freefall.core.elementTable
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Phase 4 on the emulator: the service, the visible scope, frames, the element tree, the trigger. */
@RunWith(AndroidJUnit4::class)
class SeeingTest {
    private lateinit var s: FreefallService
    private val overlays = mutableListOf<android.view.View>()

    companion object {
        @JvmStatic @AfterClass fun restore() = Device.restoreSettings()
    }

    @Before fun setUp() {
        s = Device.service()
        // Phase 6's bubble is an own window that takes touches: these tests count and place own windows themselves.
        Device.onMain { s.overlay?.showBubble(false) }
        s.ownRects = emptyList()
    }

    @After fun tearDown() {
        overlays.forEach { runCatching { Device.removeOverlay(s, it) } }
        s.ownRects = emptyList()
        Device.home()
    }

    private fun fixture(vararg extras: String): Target {
        Device.start(FIXTURE, *extras)
        val t = Device.waitFixtureInFront(s)
        // Listed is not yet drawn: wait until its pixels are on screen (a secure one never shows).
        if ("secure" !in extras) shown(FIXTURE_COLOR)
        return t
    }

    /** Waits until a Whole phone frame shows `color` (a window is listed before it is drawn and still). */
    private fun shown(color: Int) = waitFor("colour drawn", 15_000) {
        runBlocking { Screen(s, null).grab() }?.takeIf { picture(it).count(color) > 10_000 }
    }

    private fun coverOverFixture() {
        Device.start(COVER)
        waitFor("cover over the fixture", 20_000) { s.readWindows()?.takeIf { ws -> ws.any { it.pkg == COVER } && ws.any { it.pkg == FIXTURE } } }
        shown(COVER_COLOR)
    }

    private fun windowOf(pkg: String) = s.readWindows()!!.first { it.pkg == pkg }

    /** The fixture's nodes and its password fields' bounds, read directly. */
    private fun fixtureNodes(): Pair<List<AxNode>, List<Rect>> {
        val pw = mutableListOf<Rect>()
        val root = readTree(windowOf(FIXTURE).root!!, FIXTURE, pw)
        return flatten(root) to pw
    }

    private fun queryRect(nodes: List<AxNode>) = nodes.first { it.role == "field" && it.placeholder == "Search" }.rect.toRect()
    private fun List<Int>.toRect() = Rect(this[0], this[1], this[0] + this[2], this[1] + this[3])

    private fun packageOf(n: AxNode) = (n.handle as android.view.accessibility.AccessibilityNodeInfo).packageName?.toString()

    private fun table(sc: Screen, f: Frame) = runBlocking { elementTable(sc.tree(), Mapping(f.region, f.width, f.height)).first }

    private fun overlay(r: Rect, color: Int): Rect {
        overlays += Device.addOverlay(s, r, color)
        // The window list reports where the window really is (the status bar may shift it).
        return waitFor("own overlay listed", 10_000) { s.readWindows()?.firstOrNull { it.pkg == s.packageName && it.type == 4 }?.bounds }
    }

    // ---- the scope function, with stand-in windows ------------------------------------------

    private val display = Rect(0, 0, 1080, 2400)
    private fun win(id: Int, layer: Int, pkg: String?, r: Rect, type: Int = 1) = Win(id, type, layer, pkg, r, Region(r))

    @Test fun rule5_scopeCutsOwnWindowsAndExtraRects() {
        val app = win(1, 0, "t", display)
        val own = win(2, 2, "freefall.android", Rect(0, 0, 500, 500), type = 4)
        val extra = Rect(600, 600, 700, 700)
        for (target in listOf("t", null)) {
            val sc = visibleScope(listOf(app, own), display, "freefall.android", target, listOf(extra))
            assertFalse(sc.region.contains(100, 100))
            assertFalse(sc.region.contains(650, 650))
            assertTrue(sc.region.contains(900, 900))
        }
        // An own window of the application type is cut too, and is never drawn.
        val ownApp = win(3, 1, "freefall.android", Rect(0, 1000, 1080, 1500))
        val sc = visibleScope(listOf(app, ownApp), display, "freefall.android", "t", emptyList())
        assertFalse(sc.region.contains(10, 1200))
        assertEquals(listOf(1), sc.draws.map { it.first.id })
        val whole = visibleScope(listOf(own, ownApp, app), display, "freefall.android", null, emptyList())
        assertEquals("Whole phone draws every window but this app's", listOf(1), whole.draws.map { it.first.id })
        // An own window is cut where it is and where it takes touches, whichever reaches further.
        val wide = Win(4, 4, 3, "freefall.android", Rect(0, 0, 500, 500), Region(0, 0, 10, 10))
        val modal = Win(5, 4, 3, "freefall.android", Rect(0, 0, 10, 10), Region(0, 0, 500, 500))
        for (w in listOf(wide, modal)) for (target in listOf("t", null)) {
            assertFalse(visibleScope(listOf(app, w), display, "freefall.android", target, emptyList()).region.contains(100, 100))
        }
        // With only own windows the scope is empty.
        assertTrue(visibleScope(listOf(ownApp), display, "freefall.android", "freefall.android", emptyList()).region.isEmpty)
    }

    @Test fun thisAppScopeKeepsOnlyUncoveredTargetParts() {
        val app = win(1, 0, "t", display)
        val other = win(2, 1, "x", Rect(0, 0, 1080, 300))
        val unknown = win(3, 2, null, Rect(0, 2000, 1080, 2400))
        val below = win(4, -1, "t", Rect(0, 0, 100, 100))
        val sc = visibleScope(listOf(below, other, app, unknown), display, "freefall.android", "t", emptyList())
        assertFalse(sc.region.contains(10, 10))
        assertFalse(sc.region.contains(10, 2100))
        assertTrue(sc.region.contains(10, 1000))
        assertEquals("lowest first; the covered one is not drawn", listOf(1), sc.draws.map { it.first.id })
        assertTrue(visibleScope(listOf(other), display, "freefall.android", "t", emptyList()).region.isEmpty)
    }

    // ---- frames and the table -----------------------------------------------------------------

    @Test fun theWholePhonesListLeavesOutWhatIsCovered() {
        val app = win(1, 0, "t", display)
        val other = win(2, 1, "x", Rect(0, 0, 1080, 300))
        val own = win(3, 2, "freefall.android", Rect(0, 1000, 500, 1500))
        val parts = uncovered(listOf(other, app, own), display, "freefall.android", listOf(Rect(600, 600, 700, 700)))
            .associate { (w, part) -> w.id to part }
        assertFalse("under another app's window", parts[1]!!.contains(10, 10))
        assertFalse("under an own window", parts[1]!!.contains(10, 1200))
        assertFalse("under an own widget", parts[1]!!.contains(650, 650))
        assertTrue(parts[1]!!.contains(900, 900))
        assertTrue("the window on top", parts[2]!!.contains(10, 10))
    }

    @Test fun rule4_passwordFieldsAreMaskedAndNotListed() {
        val t = fixture("hidden_password", "revealed_password")
        val (nodes, pw) = fixtureNodes()
        assertEquals("three password fields found: the plain one, the hidden one, the one that shows its text", 3, pw.size)
        assertTrue("a password is never read", nodes.none { REVEALED in listOfNotNull(it.title, it.value, it.label, it.placeholder) })
        val query = queryRect(nodes)
        for (sc in listOf(Screen(s, t), Screen(s, null))) {
            val f = grabFrame(sc)
            val p = picture(f)
            pw.forEach { assertTrue("password field black ($it, scope ${sc.target})", p.allBlack(it)) }
            assertFalse("the field next to it shows", p.allBlack(query))
        }
        val sc = Screen(s, t)
        val f = grabFrame(sc)
        val els = table(sc, f).map { it.element }
        assertTrue(els.any { it.role == "field" && it.placeholder == "Search" })
        assertTrue(els.any { it.role == "button" && it.title.equals("Search", true) })
        assertEquals("one field only: no password field", 1, els.count { it.role == "field" })
        assertTrue(els.none { it.placeholder == "Password" || it.placeholder == "Hidden" || it.placeholder == "Revealed" })
        assertTrue("a password is never listed", els.none { REVEALED in listOfNotNull(it.title, it.value, it.label) })
    }

    @Test fun rule4_aMovingPasswordFieldNeverShows() {
        // The field jumps, slides and rests in turn (FixtureActivity). No frame may show any of it;
        // while it rests, frames still come.
        val t = fixture("moving_password")
        for (sc in listOf(Screen(s, t), Screen(s, null))) {
            var frames = 0
            var grabs = 0
            val end = System.nanoTime() + 10_000_000_000
            while (System.nanoTime() < end) {
                grabs++
                val f = runBlocking { sc.grab() } ?: continue
                frames++
                val p = picture(f)
                assertEquals("password pixels in frame $frames of grab $grabs (scope ${sc.target})", 0, p.count(PASSWORD_COLOR))
                assertTrue("the app is in the frame", p.count(FIXTURE_COLOR) > 10_000)
            }
            Log.i("FFTEST", "moving password, scope ${sc.target}: $frames frames of $grabs grabs")
            assertTrue("frames come while the field rests (scope ${sc.target}): $frames of $grabs", frames > 0)
        }
    }

    /**
     * Sleeps until the `moving_password` fixture is `phase` ms into its cycle. It moves its field from
     * the clock: a jump up at 0, 600 ms sliding down, then 600 ms at rest (its MOVE_MS).
     */
    private fun until(phase: Long) = SystemClock.sleep(((phase - SystemClock.uptimeMillis()) % 1200 + 1200) % 1200)

    @Test fun rule4_aBusyMainThreadDoesNotLeaveOldMasks() {
        // The platform keeps a copy of every node it has handed out and renews it from events, on this
        // process's main thread. While that thread is busy the copy is old, and a mask from it is where
        // the field was. Every read starts from an empty copy (readWindows), so it asks the app itself.
        val t = fixture("moving_password")
        for (sc in listOf(Screen(s, t), Screen(s, null))) {
            grabFrame(sc) // the platform's copy now holds the field
            val release = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post { release.await() }
            try {
                var atRest = 0
                repeat(3) {
                    for (phase in longArrayOf(50, 650)) { // while it slides, then while it rests
                        until(phase)
                        val f = runBlocking { sc.grab() } ?: continue
                        assertEquals("password pixels in a frame from $phase ms into the move (scope ${sc.target})", 0, picture(f).count(PASSWORD_COLOR))
                        if (phase == 650L) atRest++
                    }
                }
                assertTrue("frames come while the main thread is busy (scope ${sc.target})", atRest > 0)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun rule4_aSlowLookDoesNotShowAFieldThatLeftAndCameBack() {
        // Two reads that agree say where a field was at each of them, not in between. Seen once on the
        // emulator: the field jumped just after the first read, the app's picture was taken, the answer for
        // another window was lost and asked for again half a second later, and by the second read the field
        // was back at rest. The frame then had the field under no mask. The fixture's clock makes the same
        // happen here: a first read just before the jump, and a second read that cannot come before the
        // field is at rest again, once because a picture's answer is late and once because the read is slow.
        fixture("moving_password")
        val app = windowOf(FIXTURE).id
        var slowed = 0
        var appAsked = false
        var late = -1 // the window asked for after the app's in this grab
        var asked = 0L // when it was first asked for
        val latePicture = Screen(s, null, shootWindow = { id, ex, cb ->
            if (late == -1 && appAsked && id != app) { late = id; asked = SystemClock.uptimeMillis(); slowed++ }
            if (id == app) appAsked = true
            if (id != late) {
                s.takeScreenshotOfWindow(id, ex, cb)
            } else {
                // No answer for this window until 650 ms after it was first asked for, however often it is asked for.
                s.takeScreenshotOfWindow(id, ex, object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                        Thread { SystemClock.sleep(maxOf(0, asked + 650 - SystemClock.uptimeMillis())); cb.onSuccess(r) }.start()
                    }
                    override fun onFailure(errorCode: Int) = cb.onFailure(errorCode)
                })
            }
        })
        var reads = 0 // of the app's tree in this grab
        val slowRead = Screen(s, null, walk = { root, pkg, into ->
            if (root.windowId == app && ++reads == 2) { slowed++; SystemClock.sleep(650) }
            readTree(root, pkg, into)
        })
        SystemClock.sleep(Tuning.SCREENSHOT_SPACING_MS) // or the first grab waits for the platform's spacing and reads after the jump
        for ((what, sc) in listOf("a late picture" to latePicture, "a slow read" to slowRead)) {
            repeat(5) { i ->
                until(1170)
                appAsked = false
                late = -1
                reads = 0
                val f = runBlocking { sc.grab() }
                val seen = f?.let { picture(it).count(PASSWORD_COLOR) }
                Log.i("FFTEST", "$what, grab $i: ${if (f == null) "no frame" else "a frame with $seen password pixels"}")
                if (seen != null) assertEquals("password pixels in the frame of grab $i ($what)", 0, seen)
            }
        }
        assertEquals("grabs that were slowed", 10, slowed)
    }

    @Test fun rule4_aSlowLookGivesAFrameOnlyWithNoPasswordFieldOnScreen() {
        // A real phone reads the screen more slowly than the emulator: the first one tried sent no frame at
        // all under Tuning.LOOK_MAX_MS. Here one read of the fixture in every look is that slow. With no
        // password field on screen the frame comes all the same (Tuning.LOOK_MAX_PLAIN_MS); with one on
        // screen there is none, and the reason says which limit it was.
        for (password in listOf(false, true)) {
            val t = if (password) fixture() else fixture("no_password")
            val app = windowOf(FIXTURE).id
            for (target in listOf(t, null)) {
                var reads = 0 // of the fixture's tree
                val sc = Screen(s, target, walk = { root, pkg, into ->
                    if (root.windowId == app && ++reads % 2 == 0) SystemClock.sleep(Tuning.LOOK_MAX_MS + 100)
                    readTree(root, pkg, into)
                })
                val what = "password field $password, scope $target"
                if (password) {
                    val whys = (1..3).map { assertNull("a frame from a slow look ($what)", runBlocking { sc.grab() }); sc.why }
                    Log.i("FFTEST", "slow looks, $what: $whys")
                    assertTrue("$whys", whys.any { it != null && "the limit is ${Tuning.LOOK_MAX_MS} ms while a password field is on screen" in it })
                } else {
                    // Three goes: the platform can lose a picture's answer by itself.
                    val f = (1..3).firstNotNullOfOrNull { runBlocking { sc.grab() } }
                    assertNotNull("no frame from a slow look ($what): ${sc.why}", f)
                    assertNull("a reason left after a frame", sc.why)
                    assertTrue(picture(f!!).count(FIXTURE_COLOR) > 10_000)
                }
                assertTrue("no look was slowed ($what)", reads >= 2)
            }
        }
    }

    @Test fun rule4_aPictureIsTakenOnlyAfterTheScreenHadTimeToDraw() {
        // A node is where its view is now; the pixels are what the app drew last, a display frame or more
        // behind. So no picture is asked for until Tuning.SETTLE_MS after the trees were read. No frame
        // went wrong on the emulator without that wait (README, "Device facts"), so the wait itself is checked.
        val t = fixture()
        for (target in listOf(t, null)) {
            var read = 0L
            var gap = Long.MAX_VALUE
            val sc = Screen(
                s, target,
                walk = { root, pkg, into -> readTree(root, pkg, into).also { read = System.nanoTime() } },
                shootWindow = { id, ex, cb -> gap = minOf(gap, System.nanoTime() - read); s.takeScreenshotOfWindow(id, ex, cb) },
            )
            grabFrame(sc)
            assertTrue("a picture was asked for ${gap / 1_000_000} ms after a tree was read (scope $target)", gap in Tuning.SETTLE_MS * 1_000_000 until 10_000_000_000)
        }
    }

    @Test fun rule4_aWindowThatSlidesUpForTheKeyboardKeepsItsMask() {
        // The keyboard comes up over the password field and the window slides its content up. Its tree then
        // has every node moved by the slide, the root too, and the window's picture is not moved.
        val t = fixture("yellow_password", "pan")
        val slide = waitFor("the window slid up", 20_000) { Rect().also(windowOf(FIXTURE).root!!::getBoundsInScreen).top.takeIf { it < 0 } }
        for (sc in listOf(Screen(s, t), Screen(s, null))) {
            val p = picture(grabFrame(sc))
            assertEquals("password pixels (scope ${sc.target}, slid by $slide)", 0, p.count(PASSWORD_COLOR))
            assertTrue("the app is in the frame (scope ${sc.target})", p.count(FIXTURE_COLOR) > 10_000)
        }
    }

    @Test fun rule4_thePasswordFieldOfAMovingWindowNeverShows() {
        // The window jumps down, slides up and rests in turn (FixtureActivity). The window list and the tree
        // are up to half a second behind a moving window (README, "Device facts"): a frame has the window
        // where the tree has it, under its mask, or does not come.
        fixture()
        Device.start(COVER, "yellow_password", "moving_window")
        val cover = Device.waitFixtureInFront(s, COVER)
        for (sc in listOf(Screen(s, cover), Screen(s, null))) {
            var frames = 0
            var shown = 0
            var grabs = 0
            val end = System.nanoTime() + 8_000_000_000
            while (System.nanoTime() < end) {
                grabs++
                val f = runBlocking { sc.grab() } ?: continue
                frames++
                val p = picture(f)
                assertEquals("password pixels in frame $frames of grab $grabs (scope ${sc.target})", 0, p.count(PASSWORD_COLOR))
                if (p.count(COVER_COLOR) > 10_000) shown++
            }
            Log.i("FFTEST", "moving window, scope ${sc.target}: the window in $shown of $frames frames of $grabs grabs")
            assertTrue("the window is in frames (scope ${sc.target}): $shown of $frames of $grabs", shown > 0)
        }
    }

    @Test fun rule4_theKeyboardIsLeftOutWhileAPasswordFieldIsOnScreen() {
        fun ime() = s.readWindows()?.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.bounds
        // Starts the fixture, taps its text field, and gives where the keyboard then takes touches.
        fun keyboard(vararg extras: String): Pair<Target, Rect> {
            val t = fixture(*extras)
            waitFor("no keyboard yet", 20_000) { s.readWindows()?.takeIf { ime() == null } }
            val q = queryRect(fixtureNodes().first)
            fun up(ms: Long) = waitFor("the keyboard up and still", ms) { ime()?.takeIf { it.height() > 300 && run { Thread.sleep(500); ime() == it } } }
            Device.shell("input tap ${q.centerX()} ${q.centerY()}")
            // A show asked for just after the last fixture's keyboard went away can time out in the system (README,
            // "Commands"): one more tap then.
            return t to (runCatching { up(10_000) }.getOrNull() ?: run {
                Log.i("FFTEST", "keyboard: not up after the first tap, tapping again")
                Device.shell("input tap ${q.centerX()} ${q.centerY()}"); up(20_000)
            })
        }
        // Without a password field the keyboard is in the frame: most of its area is keys (not black, not the app).
        val open = keyboard("no_password").second
        waitFor("the keyboard in a frame", 15_000) {
            runBlocking { Screen(s, null).grab() }?.takeIf { f ->
                val c = picture(f).colours(open)
                c.count { !Device.black(it) && !Device.near(it, FIXTURE_COLOR) } > c.size / 2
            }
        }
        // Its keys are in no list of controls.
        val whole = Screen(s, null)
        val listed = table(whole, grabFrame(whole)).map { packageOf(it.node) }
        val keys = s.readWindows()!!.first { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.pkg
        assertTrue("the app's controls and none of $keys: $listed", FIXTURE in listed && keys !in listed)
        // With one, a pressed key would spell the password out: no keyboard pixels, in either scope.
        val (t, kb) = keyboard()
        for (sc in listOf(Screen(s, null), Screen(s, t))) {
            val p = picture(grabFrame(sc))
            val bad = p.colours(kb).filterNot(Device::black)
            assertTrue("black where the keyboard is (scope ${sc.target}): ${bad.size} pixels, e.g. ${bad.take(5).map(Integer::toHexString)}", bad.isEmpty())
            assertTrue("the app is in the frame (scope ${sc.target})", p.count(FIXTURE_COLOR) > 10_000)
        }
    }

    @Test fun rule4_aPictureGoesWhereItsWindowIsOrNowhere() {
        // A picture laid down beside its window is beside its masks too. Bounds as measured on the emulator.
        val full = Rect(0, 0, 1080, 2400)
        assertEquals(Point(0, 0), place(full, full, 1080, 2400))
        // A floating window's picture has its shadow around it, the same on every side.
        assertEquals(Point(456, 1352), place(Rect(540, 1436, 1020, 2136), Rect(0, 0, 480, 700), 648, 868))
        // A window that slid its content up for the keyboard: the picture stays at the window's corner.
        assertEquals(Point(0, 0), place(Rect(0, -658, 1080, 1742), Rect(0, -658, 1080, 1742), 1080, 2400))
        // The keyboard's window starts under the status bar, whatever its listed bounds say.
        assertEquals(Point(0, 136), place(Rect(0, 136, 1080, 2400), Rect(0, 0, 1080, 2264), 1080, 2264))
        // Shown smaller than it is (an opening animation), also when the margins happen to come out even.
        assertNull(place(Rect(128, 286, 952, 2114), full, 1080, 2400))
        assertNull(place(Rect(100, 100, 500, 500), Rect(0, 0, 600, 600), 600, 600))
        // A picture smaller than its window, with an odd margin, or with unequal margins.
        assertNull(place(full, full, 1078, 2398))
        assertNull(place(full, full, 1081, 2401))
        assertNull(place(full, full, 1084, 2402))
    }

    @Test fun aScreenThatChangesWhileItIsReadGivesNoFrame() {
        val t = fixture()
        var reads = 0
        var shots = 0
        var ov: Rect? = null
        // A window opens over the fixture after the first read of the window list, and is in the list before
        // the first picture is asked for. It is one of this app's own: another app's takes longer to open
        // than a look may take (Tuning.LOOK_MAX_MS), and such a look gives no frame whatever it saw.
        val sc = Screen(s, t, walk = { root, pkg, into ->
            if (reads++ == 0) overlays += Device.addOverlay(s, Rect(100, 1000, 500, 1400), Color.GREEN)
            readTree(root, pkg, into)
        }, shootWindow = { id, ex, cb ->
            if (shots++ == 0) ov = waitFor("own overlay listed", 10_000) { s.readWindows()?.firstOrNull { it.pkg == s.packageName && it.type == 4 }?.bounds }
            s.takeScreenshotOfWindow(id, ex, cb)
        })
        val f = runBlocking { sc.grab() }
        Log.i("FFTEST", "list changed during the look: ${if (f == null) "no frame" else "a frame"}, $shots picture(s) asked for")
        assertNotNull("the window opened during the first read", ov)
        assertNull("the window list changed during the look", f)
        assertNotNull("and once it is still, frames come again", grabFrame(sc))
    }

    /**
     * A window Android has no picture of yet, as while it opens, gives no frame for a moment; one that stays so is
     * left black. A real model once planned on a dialog that was a black hole.
     */
    @Test fun aWindowThatIsNotReadyGetsAMomentBeforeItIsLeftBlack() {
        fixture()
        val id = windowOf(FIXTURE).id
        var code: Int? = AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW
        fun screen() = Screen(s, null, shootWindow = { w, ex, cb -> code.let { if (w == id && it != null) cb.onFailure(it) else s.takeScreenshotOfWindow(w, ex, cb) } })
        val sc = screen()
        waitFor("a look without the window's picture", 5_000) { runBlocking { assertNull(sc.grab()) }; sc.why?.takeIf { it.endsWith("has no picture yet") } }
        val since = SystemClock.uptimeMillis()
        val black = grabFrame(sc)
        val waited = SystemClock.uptimeMillis() - since
        assertEquals("black where the window is", 0, picture(black).count(FIXTURE_COLOR))
        assertTrue("left black after $waited ms", waited in Tuning.OPENING_MS - 500..Tuning.OPENING_MS + 1_500)
        code = null
        assertTrue("shown once it has a picture", picture(grabFrame(sc)).count(FIXTURE_COLOR) > 10_000)
        // It gets the same moment again when it closes. A protected window never has a picture: black at once.
        code = AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
        waitFor("a look without the window's picture", 5_000) { runBlocking { assertNull(sc.grab()) }; sc.why?.takeIf { it.endsWith("has no picture yet") } }
        code = AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
        val protected = screen()
        grabFrame(protected)
        assertNull(protected.why)
    }

    @Test fun aLostScreenshotAnswerIsAskedForAgain() {
        val t = fixture()
        // The platform loses the answer to a window screenshot now and then (README, "Device facts").
        // Here the first request is never answered at all: that look runs out of time.
        var asked = 0
        val sc = Screen(s, t, shootWindow = { id, ex, cb -> if (asked++ > 0) s.takeScreenshotOfWindow(id, ex, cb) })
        val t0 = System.nanoTime()
        // No frame, and no black one either. Nor a second look: the session stamped this one's time before it began.
        runBlocking { assertNull("no answer: no frame", sc.grab()) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals("looks in one grab", 1, asked)
        assertTrue("gave up at the end of its time: $ms ms", ms in Tuning.LOOK_MAX_MS - Tuning.SETTLE_MS..5_000)
        val f = grabFrame(sc)
        assertEquals(1, f.windows)
        assertTrue(picture(f).count(FIXTURE_COLOR) > 10_000)
    }

    @Test fun rule4_anUnreadableTreeGivesNoFrame() {
        val t = fixture()
        assertNotNull(grabFrame(Screen(s, null)))
        var failing = false
        // Every tree read fails while `failing`, the status bar's too.
        val walk: (android.view.accessibility.AccessibilityNodeInfo, String?, MutableList<Rect>) -> AxNode = { root, pkg, into ->
            if (failing) throw TreeUnreadable("test")
            readTree(root, pkg, into)
        }
        val whole = Screen(s, null, walk)
        val app = Screen(s, t, walk)
        grabFrame(whole); grabFrame(app)
        failing = true
        repeat(3) { runBlocking { assertNull(whole.grab()); assertNull(app.grab()) } }
        // The reason names the window, for the user to read (FreefallService.begin).
        for (sc in listOf(whole, app)) assertTrue("${sc.why}", sc.why!!.endsWith("cannot be read (test)"))
        assertThrows(TreeUnreadable::class.java) { runBlocking { app.tree() } }
        // Only the status bar unreadable: still no frame in Whole phone scope.
        val systemUi = Screen(s, null, walk = { root, pkg, into ->
            if (root.packageName == "com.android.systemui") throw TreeUnreadable("test")
            readTree(root, pkg, into)
        })
        repeat(3) { runBlocking { assertNull(systemUi.grab()) } }
        assertTrue("${systemUi.why}", "com.android.systemui" in systemUi.why!! && systemUi.why!!.endsWith("cannot be read (test)"))
        // And once a frame comes, no reason is left.
        grabFrame(whole.also { failing = false })
        assertNull(whole.why)
    }

    /**
     * Two readers at once each get the whole tree. Android answers one of two fetches of the same node with nothing
     * (README, "Device facts"), and a reader took that for a node that went away: the step the user had just allowed
     * was refused, about once in twelve.
     */
    @Test fun twoReadersAtOnceEachGetTheWholeTree() {
        fixture()
        val whole = fixtureNodes().first.size
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(200) { round ->
                val go = CountDownLatch(1)
                val both = List(2) { pool.submit<Int> { go.await(); fixtureNodes().first.size } }
                go.countDown()
                assertEquals("round $round", listOf(whole, whole), both.map { it.get() })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun frameShapeAndCount() {
        val t = fixture()
        val a = grabFrame(Screen(s, t))
        assertEquals(listOf(0.0, 0.0, 1080.0, 2400.0), a.region)
        assertEquals(576 to 1280, a.width to a.height)
        assertEquals(1, a.windows)
        val b = grabFrame(Screen(s, null))
        assertNull(b.windows)
        assertTrue(picture(b).anyNear(queryRect(fixtureNodes().first).let { Rect(0, it.bottom + 40, 1080, it.bottom + 200) }, FIXTURE_COLOR))
    }

    @Test fun coveredPartIsBlackAndBackgroundGivesNoFrame() {
        val t = fixture()
        coverOverFixture()
        val cover = windowOf(COVER).bounds
        val sc = Screen(s, t)
        val f = grabFrame(sc)
        val p = picture(f)
        assertTrue("covered part black", p.allBlack(cover))
        assertEquals("no cover pixels anywhere", 0, p.count(COVER_COLOR))
        assertTrue(p.anyNear(Rect(0, cover.top, cover.left, cover.bottom), FIXTURE_COLOR))
        Device.home()
        waitFor("fixture gone", 20_000) { s.readWindows()?.takeIf { ws -> ws.none { it.pkg == FIXTURE } } }
        repeat(3) { runBlocking { assertNull("fixture in the background: no frame", sc.grab()) } }
    }

    @Test fun rule10_onlyTheTargetsPixelsAndElements() {
        fixture()
        coverOverFixture()
        val cover = Device.waitFixtureInFront(s, COVER)
        val sc = Screen(s, cover)
        // A window that has just opened can give a picture that cannot be placed yet: no frame then, and after
        // a second (Tuning.OPENING_MS) one where it is black and not counted. Wait for the frame that has it.
        val f = waitFor("the cover in a frame", 15_000) { runBlocking { sc.grab() }?.takeIf { it.windows == 1 } }
        val p = picture(f)
        assertEquals("no fixture pixels", 0, p.count(FIXTURE_COLOR))
        val cb = windowOf(COVER).bounds
        // Placed right: the window's top band (its padding) is the cover's colour up to its edges.
        val band = p.colours(Rect(cb.left, cb.top, cb.right, cb.top + 120))
        assertTrue("cover drawn at its bounds $cb: windows=${f.windows} refusal=${sc.lastRefusal} off=${band.filterNot { Device.near(it, COVER_COLOR) }.take(5).map(Integer::toHexString)} of ${band.size}",
            band.all { Device.near(it, COVER_COLOR) })
        val nodes = runBlocking { sc.tree() }.flatMap(::flatten)
        assertTrue("the cover's tree is read", nodes.isNotEmpty())
        assertTrue("only the cover's nodes", nodes.all { it.ofTarget && (it.handle as android.view.accessibility.AccessibilityNodeInfo).packageName == COVER })
        val coverBounds = windowOf(COVER).bounds
        table(sc, f).forEach { l ->
            val r = l.node.rect.toRect()
            assertTrue("listed node inside the cover window: $r", coverBounds.contains(r.centerX(), r.centerY()))
        }
    }

    @Test fun rule5_ownWindowsAndRectsAreBlackAndNeverTheTarget() {
        val t = fixture()
        val query = queryRect(fixtureNodes().first)
        val ov = overlay(Rect(query.left, query.top - 136, query.right, query.bottom - 136), Color.GREEN)
        assertEquals("an own overlay is never the target", FIXTURE, s.frontTarget()?.pkg)
        val extra = Rect(0, ov.bottom + 300, 1080, ov.bottom + 500)
        s.ownRects = listOf(extra)
        for (sc in listOf(Screen(s, t), Screen(s, null))) {
            val f = grabFrame(sc)
            val p = picture(f)
            assertTrue("own overlay black (scope ${sc.target})", p.allBlack(ov))
            assertTrue("extra rect black (scope ${sc.target})", p.allBlack(extra))
            assertEquals(0, p.count(Color.GREEN))
            if (sc.target != null) {
                assertTrue(runBlocking { sc.tree() }.flatMap(::flatten).none { it.label == "own overlay" })
                assertTrue("own windows add no elements", table(sc, f).all { (it.node.handle as android.view.accessibility.AccessibilityNodeInfo).packageName == FIXTURE })
            }
        }
        // This app's activity in front: the target is another app or none, never this one.
        Device.start("freefall.android")
        waitFor("own activity listed", 20_000) { s.readWindows()?.firstOrNull { it.pkg == s.packageName && it.type == 1 } }
        assertTrue(s.frontTarget()?.pkg != s.packageName)
        runBlocking { assertNull("own activity alone: nothing to draw", Screen(s, Target(s.packageName, "Freefall")).grab()) }
    }

    /** Whole phone: the controls of every app but this one, where the frame shows them. */
    @Test fun theWholePhonesListHasWhatItsFrameShows() {
        fixture()
        coverOverFixture()
        val sc = Screen(s, null)
        fun listed() = table(sc, grabFrame(sc)).map { packageOf(it.node) to it.node }
        fun List<Pair<String?, AxNode>>.has(pkg: String, role: String) = any { (p, n) -> p == pkg && n.role == role }
        val before = listed()
        assertTrue("both apps' controls: $before", listOf(FIXTURE, COVER).all { before.has(it, "field") && before.has(it, "button") })
        assertTrue("a password field is never listed", before.none { (_, n) -> n.secure || n.placeholder == "Password" })
        // The status bar is in the picture only: Android 14 describes its icons with the titles of notifications.
        val bar = s.readWindows()!!.first { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.bounds.top == 0 }.pkg
        assertTrue("nothing of the status bar ($bar): $before", before.none { (p, _) -> p == bar })
        val query = queryRect(fixtureNodes().first)
        overlay(Rect(query.left, query.top - 136, query.right, query.bottom - 136), Color.GREEN)
        val after = listed()
        assertFalse("the field under an own window: $after", after.has(FIXTURE, "field"))
        assertTrue("the button beside it", after.has(FIXTURE, "button"))
        assertTrue("nothing of this app", after.none { (p, _) -> p == s.packageName })
    }

    @Test fun rule5_anOwnWindowThatTakesNoTouchesIsNotInFrames() {
        val t = fixture()
        // Like the ink layer of Phase 6. The window list does not have such a window, so the scope cannot
        // cut it out. It is not in frames because a frame is made of the other apps' own pictures.
        overlays += Device.addOverlay(s, Rect(100, 1000, 500, 1400), Color.GREEN, touchable = false)
        waitFor("the overlay on the display", 10_000) {
            val shot = Device.automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            Device.near(shot.getPixel(300, 1300), Color.GREEN).also { shot.recycle() }.takeIf { it }
        }
        assertTrue("not in the window list", s.readWindows()!!.none { it.pkg == s.packageName })
        for (sc in listOf(Screen(s, t), Screen(s, null))) {
            val p = picture(grabFrame(sc))
            assertEquals("own pixels (scope ${sc.target})", 0, p.count(Color.GREEN))
            assertTrue("the app shows where the overlay is (scope ${sc.target})", p.anyNear(Rect(150, 1190, 450, 1350), FIXTURE_COLOR))
        }
    }

    // ---- verify items -----------------------------------------------------------------------

    @Test fun verify_secureWindowIsRefusedAndBlack() {
        val t = fixture("secure")
        val app = Screen(s, t)
        val f = grabFrame(app)
        assertEquals("secure window not drawn", 0, f.windows)
        assertEquals(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW, app.lastRefusal)
        val full = Rect(0, 0, 1080, 2400)
        assertTrue(picture(f).allBlack(full))
        assertTrue("a window that is not drawn adds no elements", table(app, f).isEmpty())
        val d = picture(grabFrame(Screen(s, null)))
        assertEquals(0, d.count(FIXTURE_COLOR))
        // Whole phone: the status bar is another window and is drawn; all below it is the secure window's, left black.
        val bar = windowOf("com.android.systemui").bounds
        assertFalse("the status bar is drawn", d.allBlack(bar))
        val bad = d.colours(Rect(windowOf(FIXTURE).bounds).apply { top = bar.bottom }).filterNot(Device::black)
        assertTrue("black where the secure window is: ${bad.size} pixels, e.g. ${bad.take(5).map(Integer::toHexString)}", bad.isEmpty())
        // A secure window over another app's: black where it is, so nothing of the window under it shows there.
        fixture()
        Device.start(COVER, "secure")
        val cover = waitFor("the secure cover listed", 20_000) { s.readWindows()?.firstOrNull { it.pkg == COVER }?.bounds }
        val over = picture(waitFor("the app around the cover in a frame", 15_000) {
            runBlocking { Screen(s, null).grab() }?.takeIf { picture(it).count(FIXTURE_COLOR) > 10_000 }
        })
        assertTrue("black where the secure cover is ($cover)", over.allBlack(cover))
    }

    @Test fun verify_windowShotOfAnotherAppHasNoOverlay() {
        fixture()
        val ov = overlay(Rect(100, 1000, 500, 1400), Color.GREEN)
        val id = windowOf(FIXTURE).id
        val shot = waitFor("window screenshot", 10_000) { runBlocking { rawWindowShot(id) } }
        assertTrue("fixture colour where the overlay is", Device.near(shot.getPixel(ov.centerX(), ov.centerY()), FIXTURE_COLOR))
        shot.recycle()
    }

    private suspend fun rawWindowShot(id: Int): Bitmap? = suspendCancellableCoroutine { c ->
        s.takeScreenshotOfWindow(id, Executors.newSingleThreadExecutor(), object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                val hb = r.hardwareBuffer
                try { c.resume(Bitmap.wrapHardwareBuffer(hb, r.colorSpace)!!.copy(Bitmap.Config.ARGB_8888, false)) } finally { hb.close() }
            }
            override fun onFailure(errorCode: Int) = c.resume(null)
        })
    }

    // ---- through a real Session ---------------------------------------------------------------

    /** Plays the brain like core's FakeBrain: answers session.create with a good proof, keeps what was sent. */
    private class Brain(val token: String = "t".repeat(32)) : Transport {
        private val ch = Channel<Incoming>(Channel.UNLIMITED)
        override val incoming = ch
        val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val binaries: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
        override fun sendText(text: String): Boolean {
            texts += text
            val m = JSONObject(text)
            if (m.getString("type") == "session.create") {
                val proof = Owner.proof(token, OWNER_BRAIN_ROLE, m.getJSONObject("data").getString("owner_nonce"))
                ch.trySend(Incoming.Text("""{"type":"session.created","id":"b1","session":"s1","ts":1.0,"data":{"session":"s1","brain":"freefall/0.2","provider":"anthropic:claude-x","decider":"fake","stt":"openai:whisper","owner_proof":"$proof"}}"""))
            }
            return true
        }
        override fun sendBinary(bytes: ByteArray): Boolean { binaries += bytes; return true }
        override fun close(code: Int) { ch.close() }
        fun of(t: String) = texts.map(::JSONObject).filter { it.getString("type") == t }.map { it.getJSONObject("data") }
    }

    private object NoInput : Input {
        override val name = "accessibility"
        override suspend fun perform(gesture: Gesture, mode: Mode): String = throw DeviceError("bad_command: no input in Phase 4")
    }

    private class Store : ConsentStore {
        override fun accepted(): Set<String>? = null
        override fun remember(names: Set<String>) {}
    }

    private fun session(brain: Brain, sc: Screen, scope: CoroutineScope, yes: Boolean) = Session(
        SessionConfig(brain.token, 1080, 2400, Mode.DryRun, sc.target?.label), brain, sc, sc,
        NoInput, object : Hooks { override suspend fun consent(all: List<String>, new: List<String>) = yes }, Store(), scope,
    )

    @Test fun unchangedScreenSendsTheUnchangedTable() {
        val t = fixture()
        coverOverFixture()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val brain = Brain()
            val session = session(brain, Screen(s, t), scope, yes = true)
            runBlocking {
                session.start()
                waitFor("first frame sent", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
                waitFor("second frame sent", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
            }
            val tables = brain.of("ax.elements")
            assertEquals(2, tables.size)
            assertTrue(tables[0].getJSONArray("elements").length() > 0)
            assertTrue(tables[1].optBoolean("unchanged"))
            assertEquals(2, brain.binaries.size)
            // Rule 10: no app name but the target's in anything sent.
            brain.texts.forEach { assertFalse(it, it.contains("Cover") || it.contains(COVER)) }
            assertEquals("Fixture", brain.of("session.create")[0].getString("target_app"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun rule3_noScreenshotUnlessAsked() {
        val t = fixture()
        val n = s.screenshots.get()
        // Events happen (another app starts) while nobody runs the trigger.
        Device.start(COVER)
        Device.waitFixtureInFront(s, COVER)
        Thread.sleep(Tuning.HEARTBEAT_MS * 2) // a negative check: nothing may come in this time
        assertEquals("no screenshot while nobody asks", n, s.screenshots.get())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = session(Brain(), Screen(s, t), scope, yes = false)
            runBlocking {
                assertFalse(session.captureOnce())
                assertThrows(SessionRefused::class.java) { runBlocking { session.start() } }
                assertFalse(session.captureOnce())
            }
            assertEquals("consent no: no screenshot", n, s.screenshots.get())
        } finally {
            scope.cancel()
        }
    }

    // ---- the trigger ------------------------------------------------------------------------

    @Test fun triggerRunsAtOnceOnHeartbeatAndKeepsTheGap() = runBlocking {
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        val t0 = System.nanoTime() / 1_000_000
        val job = launch(Dispatchers.Default) { s.runCaptures { starts.add(System.nanoTime() / 1_000_000) } }
        // Events during the run: the fixture starts.
        Device.start(FIXTURE)
        delay(3_000)
        // A second caller fails at once (the timeout only keeps a broken check from hanging the suite).
        val second = runCatching { kotlinx.coroutines.withTimeout(2_000) { s.runCaptures { true } } }.exceptionOrNull()
        assertTrue("second caller: $second", second is IllegalStateException && second !is kotlinx.coroutines.CancellationException)
        val stopped = System.nanoTime() / 1_000_000
        job.cancelAndJoin()
        val after = starts.size
        delay(1_500)
        assertEquals("nothing after cancel", after, starts.size)
        assertTrue("at once", starts[0] - t0 < 300)
        val gaps = starts.zipWithNext { a, b -> b - a }
        Log.i("FFTEST", "trigger gaps $gaps")
        assertTrue("never closer than the gap: $gaps", gaps.all { it >= Tuning.CAPTURE_GAP_MS - 5 })
        assertTrue("at least once a second: $gaps", gaps.all { it <= Tuning.HEARTBEAT_MS + 300 })
        assertTrue("still beating at the end: ${stopped - starts.last()} ms", stopped - starts.last() <= Tuning.HEARTBEAT_MS + 300)
        // The loop can be run again once the first caller is gone.
        val again = launch(Dispatchers.Default) { s.runCaptures { true } }
        delay(200)
        again.cancelAndJoin()
    }

    /** After a look without a frame the next comes as soon as the gap allows, but not for ever. */
    @Test fun theTriggerLooksAgainSoonAfterALookWithoutAFrame() = runBlocking {
        val starts = Collections.synchronizedList(mutableListOf<Long>())
        val job = launch(Dispatchers.Default) { s.runCaptures { starts.add(System.nanoTime() / 1_000_000); false } }
        delay(Tuning.MISSED_LOOKS * Tuning.CAPTURE_GAP_MS + 3 * Tuning.HEARTBEAT_MS)
        job.cancelAndJoin()
        val gaps = starts.zipWithNext { a, b -> b - a }
        assertTrue("soon: $gaps", gaps.take(Tuning.MISSED_LOOKS).all { it <= Tuning.CAPTURE_GAP_MS + 150 })
        // The home screen is still: from here on only the heartbeat, or an event of some other window.
        assertTrue("not for ever: $gaps", gaps.drop(Tuning.MISSED_LOOKS).any { it > 2 * Tuning.CAPTURE_GAP_MS })
    }

    /** Timings for the README (logged as FFTEST); asserts only that frames come. */
    @Test fun measure() {
        fun time(what: String, t: Target, atLeast: Int) {
            for ((name, sc) in listOf("app" to Screen(s, t), "phone" to Screen(s, null))) {
                val frames = (1..3).count {
                    Thread.sleep(Tuning.CAPTURE_GAP_MS)
                    val a = System.nanoTime()
                    val f = runBlocking { sc.grab() }
                    Log.i("FFTEST", "grab $what $name ${(System.nanoTime() - a) / 1_000_000} ms jpeg=${f?.jpeg?.size}")
                    f != null
                }
                assertTrue("$what, $name: $frames frames of 3 grabs", frames >= atLeast)
            }
            Log.i("FFTEST", "$what: ${Device.treeOf(s, t).size} nodes")
        }
        time("fixture", fixture(), 2) // a lost answer costs a frame
        // A real app, for what a larger tree costs (it is read twice per frame). Its screen may still be loading.
        Device.shell("am start -W -a android.settings.SETTINGS")
        val settings = waitFor("Settings in front", 20_000) { s.frontTarget()?.takeIf { it.pkg == "com.android.settings" } }
        grabFrame(Screen(s, null))
        time("settings", settings, 1)
    }
}
