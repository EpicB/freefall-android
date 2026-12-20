package freefall.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Region
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import freefall.android.Device.COVER
import freefall.android.Device.COVER_COLOR
import freefall.android.Device.FIXTURE
import freefall.android.Device.FIXTURE_COLOR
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

    @Test fun rule4_passwordFieldsAreMaskedAndNotListed() {
        val t = fixture("hidden_password")
        val (nodes, pw) = fixtureNodes()
        assertEquals("both password fields found, the hidden one too", 2, pw.size)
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
        assertTrue(els.none { it.placeholder == "Password" || it.placeholder == "Hidden" })
    }

    @Test fun rule4_anUnreadableTreeGivesNoFrame() {
        val t = fixture()
        assertNotNull(grabFrame(Screen(s, null)))
        var failing = false
        // Every tree read fails while `failing`: the status bar's too, a window Whole phone does not walk for elements.
        val walk: (android.view.accessibility.AccessibilityNodeInfo, String?, MutableList<Rect>) -> AxNode = { root, pkg, into ->
            if (failing) throw TreeUnreadable("test")
            readTree(root, pkg, into)
        }
        val whole = Screen(s, null, walk)
        val app = Screen(s, t, walk)
        grabFrame(whole); grabFrame(app)
        failing = true
        repeat(3) { runBlocking { assertNull(whole.grab()); assertNull(app.grab()) } }
        assertThrows(TreeUnreadable::class.java) { runBlocking { app.tree() } }
        // Only the status bar unreadable: still no frame in Whole phone scope.
        val systemUi = Screen(s, null) { root, pkg, into ->
            if (root.packageName == "com.android.systemui") throw TreeUnreadable("test")
            readTree(root, pkg, into)
        }
        repeat(3) { runBlocking { assertNull(systemUi.grab()) } }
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
        val f = grabFrame(sc)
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

    // ---- verify items -----------------------------------------------------------------------

    @Test fun verify_secureWindowIsRefusedAndBlack() {
        val t = fixture("secure")
        val app = Screen(s, t)
        val f = grabFrame(app)
        assertEquals("secure window not drawn", 0, f.windows)
        assertEquals(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW, app.lastRefusal)
        val full = Rect(0, 0, 1080, 2400)
        assertTrue(picture(f).allBlack(full))
        val df = grabFrame(Screen(s, null))
        val d = picture(df)
        // The status bar and the gesture handle are drawn over the secure window (seen: README); the rest is its area.
        val area = Rect(windowOf(FIXTURE).bounds).apply { top = windowOf("com.android.systemui").bounds.bottom; bottom -= 150 }
        assertEquals(0, d.count(FIXTURE_COLOR))
        val bad = d.colours(area).filterNot(Device::black)
        assertTrue("display shot black where the secure window is: ${bad.size} pixels, e.g. ${bad.take(5).map { Integer.toHexString(it) }}", bad.isEmpty())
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
        val job = launch(Dispatchers.Default) { s.runCaptures { starts += System.nanoTime() / 1_000_000 } }
        // Events during the run: the fixture starts.
        Device.start(FIXTURE)
        delay(3_000)
        // A second caller fails at once (the timeout only keeps a broken check from hanging the suite).
        val second = runCatching { kotlinx.coroutines.withTimeout(2_000) { s.runCaptures { } } }.exceptionOrNull()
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
        val again = launch(Dispatchers.Default) { s.runCaptures { } }
        delay(200)
        again.cancelAndJoin()
    }

    /** Timings for the README (logged as FFTEST); asserts only that frames come. */
    @Test fun measure() {
        val t = fixture()
        for ((name, sc) in listOf("app" to Screen(s, t), "phone" to Screen(s, null))) {
            repeat(3) {
                Thread.sleep(Tuning.CAPTURE_GAP_MS)
                val a = System.nanoTime()
                val f = runBlocking { sc.grab() }
                Log.i("FFTEST", "grab $name ${(System.nanoTime() - a) / 1_000_000} ms jpeg=${f?.jpeg?.size}")
                assertNotNull(f)
            }
        }
    }
}
