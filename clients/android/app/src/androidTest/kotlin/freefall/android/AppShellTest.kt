package freefall.android

import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.android.Device.FIXTURE
import freefall.android.Device.shell
import freefall.android.Device.waitFor
import freefall.core.AxNode
import freefall.core.ConsentStore
import freefall.core.DeviceError
import freefall.core.Gesture
import freefall.core.Hooks
import freefall.core.Mode
import freefall.core.Session
import freefall.core.SessionConfig
import freefall.core.SessionRefused
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 7 on the emulator: the app's screen, its settings, the key store, the consent question and
 * the brain's configuration. Each test starts from and leaves no stored data (settings, consent, keys).
 * No test reaches a model provider: tasks use the fake models, and the one real provider here has no key.
 */
@RunWith(AndroidJUnit4::class)
class AppShellTest {
    private lateinit var s: FreefallService
    private val ov get() = s.overlay!!
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private var scenario: ActivityScenario<MainActivity>? = null

    companion object {
        private const val TAG = "AppShellTest"
        /** Made up, with a marker to search for. Never combined with a real provider in a running task. */
        private const val MARKER = "FFTESTKEYMARKER"
        private val KEY = "sk-or-v1-$MARKER-" + java.util.UUID.randomUUID().toString().replace("-", "")
        private const val ENV = "OPENROUTER_API_KEY"
        private const val MISSING = "No key for OpenRouter. Paste it in Settings > Models."
        /** The task and the text typed in it, for the on-disk check (made-up words, found nowhere else). */
        private const val TASK = "search the list for the made-up word"
        private const val TYPED = "Qorvexal"
        /**
         * For the last-task record (rule 14): made-up words, found nowhere else. New for each run: the log
         * keeps lines from earlier runs (a failure message, say).
         */
        private val RUN_WORD = "zel" + (1..6).map { ('a'..'z').random() }.joinToString("")
        private val LAST_TASK = "look the list over for the invented word $RUN_WORD"
        private val LAST_TYPED = RUN_WORD.replaceFirstChar { it.uppercase() } + "vic"
        @JvmStatic @AfterClass fun restore() = Device.restoreSettings()
    }

    @Before fun setUp() {
        s = Device.service()
        Device.clearAppData(ctx)
        Device.onMain { ov.showBubble(true) }
        runBlocking { ov.claimStop() }?.invoke() // as a task does: an earlier test's Stop is not this test's
        s.hooks = s.asking(ov)
        s.consentStore = Settings(ctx).consent
    }

    @After fun tearDown() {
        scenario?.close(); scenario = null
        runBlocking { s.shutdown() }
        s.brainConfig = "{}"
        s.hooks = ov
        s.consentStore = Device.Forgetful
        s.driveConsent = false
        ov.consentWaitMs = Tuning.CONSENT_WAIT_MS
        Device.clearAppData(ctx)
        Device.home()
    }

    // ---- helpers --------------------------------------------------------------------------

    private fun <T> main(get: () -> T): T { var v: Any? = null; Device.onMain { v = get() }; @Suppress("UNCHECKED_CAST") return v as T }
    private fun onScreen(v: View): Rect = main { IntArray(2).also(v::getLocationOnScreen).let { Rect(it[0], it[1], it[0] + v.width, it[1] + v.height) } }
    private fun tap(v: View) = onScreen(v).let { shell("input tap ${it.centerX()} ${it.centerY()}") }
    private fun up(v: View) = main { v.isAttachedToWindow && v.isShown && v.width > 0 }
    private fun stopShown() = main { ov.bubble.stop.visibility == View.VISIBLE && ov.bubble.stop.isAttachedToWindow }
    private fun default(): Target = Device.start(FIXTURE).let { Device.waitFixtureInFront(s) }
    private fun AxNode.says(text: String) = listOf(title, label, value, placeholder).any { it?.contains(text) == true }

    /** The consent question, once its window is in the window list (a tap on a window added a moment ago can be lost). */
    private fun question() = waitFor("the question", 10_000) {
        main { ov.question }?.takeIf { q -> up(q.root) && main { q.allow.height > 0 && q.cancel.height > 0 } && onScreen(q.root).let { r -> s.windows.any { w -> Rect().also(w::getBoundsInScreen) == r } } }
    }
    private fun noQuestion() = waitFor("the question closed", 5_000) { (main { ov.question } == null).takeIf { it } }

    private fun withScope(block: (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(scope) } finally { scope.cancel() }
    }

    private fun <T> Deferred<T>.within(ms: Long = 10_000): T = runBlocking { withTimeout(ms) { await() } }

    private fun brainConfig(provider: String?) = JSONObject().apply { if (provider != null) put("provider", provider) }
        .put("decider", "fake").put("data_dir", ctx.cacheDir.resolve("brain-test").path).toString()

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

    private fun pyEnv(name: String): String? {
        if (!Python.isStarted()) Python.start(AndroidPlatform(ctx))
        return Python.getInstance().getModule("os")["environ"]!!.callAttr("get", name)?.toString()
    }

    /** The app's screen, past the disclosure. */
    private fun app(): MainActivity {
        Settings(ctx).disclosureAccepted = true
        return launch()
    }

    private fun launch(): MainActivity {
        val sc = ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
        var a: MainActivity? = null
        sc.onActivity { a = it }
        return a!!
    }

    /** Files under the app's whole data directory (brain home, cache, no_backup, prefs) that hold `text` as it is. */
    private fun filesHolding(text: String): List<String> {
        val needle = text.toByteArray()
        return File(ctx.applicationInfo.dataDir).walkTopDown().filter { it.isFile && it.canRead() }.filter { f ->
            runCatching { f.readBytes().let { b -> indexOf(b, needle) >= 0 } }.getOrDefault(false)
        }.map { it.path }.toList()
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun inLogcat(text: String) = shell("logcat -d").contains(text)

    /** No plain copy of the key anywhere this app writes, nor in the system log. Messages never hold the key. */
    private fun keyNowhere(when_: String) {
        val files = filesHolding(MARKER)
        assertTrue("$when_: the key's marker is in $files", files.isEmpty())
        // This run's key, not the marker: the log keeps lines from earlier runs (a break's failure message, say).
        assertFalse("$when_: the key is in logcat", inLogcat(KEY))
    }

    private fun refused(code: String, block: () -> Any?) {
        try {
            block()
            fail("expected $code")
        } catch (e: DeviceError) {
            assertTrue("${e.error} is not $code", e.error.startsWith(code))
        }
    }

    // ---- first run ------------------------------------------------------------------------

    /** The disclosure comes first, nothing ticked; the bubble stays hidden until Agree, also for a service that connects before it. */
    @Test fun firstRunShowsTheDisclosureAndHidesTheBubbleUntilAgree() {
        // A service that connects before the user agreed: no bubble.
        shell("settings delete secure enabled_accessibility_services")
        waitFor("the service off", 10_000) { (FreefallService.connected.value == null).takeIf { it } }
        s = Device.service()
        s.hooks = s.asking(ov)
        Thread.sleep(500)
        assertFalse("the bubble shows before the disclosure was agreed to", up(ov.bubble.root))
        val a = launch()
        val agree = main { a.agree }
        assertTrue("no Agree button", agree != null)
        assertTrue("settings reachable before Agree", main { a.providers.isEmpty() && a.keyField == null && a.status == null })
        // A tap before the window takes input goes to the activity's input sink and is dropped ("Device facts").
        waitFor("the disclosure ready for a tap", 5_000) { main { a.hasWindowFocus() && agree!!.isLaidOut && agree.width > 0 }.takeIf { it } }
        tap(agree!!)
        waitFor("the settings", 5_000) { main { a.status }?.takeIf { up(it) } }
        assertTrue(Settings(ctx).disclosureAccepted)
        waitFor("the bubble", 5_000) { up(ov.bubble.root).takeIf { it } }
        assertEquals(MainActivity.SERVICE_ON, waitFor("the status", 5_000) { main { a.status?.text?.toString() }?.takeIf { it.isNotEmpty() } })
    }

    // ---- rule 1 ---------------------------------------------------------------------------

    /** Rule 1: fresh settings are Dry-run and Whole phone; a stored default is what the box starts with; Background still forces This app. */
    @Test fun rule1_theBoxStartsWithTheStoredDefaults() {
        val fresh = Settings(ctx)
        assertEquals(Mode.DryRun, fresh.mode)
        assertFalse(fresh.thisApp)
        assertFalse(fresh.driveConsent)
        default()
        fun box(): Overlay.Box {
            Device.onMain { ov.showBubble(false); ov.showBubble(true); ov.openBox() }
            return waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        }
        box().let { b -> assertTrue(main { b.modes.getValue(Mode.DryRun).isChecked && b.whole.isChecked && !b.thisApp.isChecked }) }
        // Stored through the app's screen.
        val a = app()
        waitFor("the settings", 5_000) { main { a.status } }
        Settings(ctx).mode = Mode.Guide; Settings(ctx).thisApp = true
        scenario?.close(); scenario = null
        default()
        box().let { b -> assertTrue("Guide and This app", main { b.modes.getValue(Mode.Guide).isChecked && b.thisApp.isChecked && !b.whole.isChecked }) }
        Settings(ctx).mode = Mode.Background; Settings(ctx).thisApp = false
        box().let { b -> assertTrue("Background forces This app", main { b.modes.getValue(Mode.Background).isChecked && b.thisApp.isChecked && !b.whole.isEnabled }) }
        Device.onMain { ov.showBubble(false); ov.showBubble(true) }
    }

    // ---- rule 3: the consent question -----------------------------------------------------

    /**
     * Rule 3: the question names every company, marks the new ones, and nothing is captured before
     * a yes. A yes is remembered (a new store sees it); a new name asks again; a no remembers nothing.
     */
    @Test fun rule3_theQuestionNamesEveryCompanyAndNothingGoesBeforeAYes() = withScope { scope ->
        val shots = s.screenshots.get()
        val asked = AtomicInteger()
        val hooks = object : Hooks by s.asking(ov) {
            val inner = s.asking(ov)
            override suspend fun consent(all: List<String>, new: List<String>): Boolean { asked.incrementAndGet(); return inner.consent(all, new) }
        }
        fun session(brain: Brain): Session {
            val sc = Screen(s, null)
            return Session(SessionConfig(brain.token, 1080, 2400), brain, sc, sc, Hands(s, null), hooks, Settings(ctx).consent, scope)
        }
        // A first company: asked, nothing captured meanwhile, Allow.
        val b1 = Brain(provider = "anthropic:claude-x", stt = "off")
        val s1 = session(b1)
        val start1 = scope.async { s1.start() }
        val q1 = question()
        assertEquals("• Anthropic  (new)", main { q1.names.text.toString() })
        Thread.sleep(1_500)
        assertFalse(runBlocking { s1.captureOnce() })
        assertEquals("screenshots before a yes", shots, s.screenshots.get())
        assertTrue(b1.of("media.frame.meta").isEmpty())
        tap(q1.allow)
        start1.within()
        noQuestion()
        assertEquals(setOf("Anthropic"), Settings(ctx).consent.accepted())
        waitFor("a frame after the yes", 15_000) { runBlocking { s1.captureOnce() }.takeIf { it } }
        runBlocking { s1.close() }
        // A second company with the first: every one is named, only the new one marked. Cancel.
        val shots2 = s.screenshots.get()
        val b2 = Brain(provider = "anthropic:claude-x", stt = "openai:gpt-4o-mini-transcribe")
        val s2 = session(b2)
        val start2 = scope.async { runCatching { s2.start() }.exceptionOrNull() }
        val q2 = question()
        assertEquals("• Anthropic\n• OpenAI  (new)", main { q2.names.text.toString() })
        tap(q2.cancel)
        assertTrue(start2.within() is SessionRefused)
        noQuestion()
        assertFalse(runBlocking { s2.captureOnce() })
        assertEquals("screenshots after a no", shots2, s.screenshots.get())
        assertEquals("a no remembers nothing", setOf("Anthropic"), Settings(ctx).consent.accepted())
        // Known names only: no question, from a store made anew.
        val n = asked.get()
        val s3 = session(Brain(provider = "anthropic:claude-x", stt = "off"))
        scope.async { s3.start() }.within()
        assertEquals("asked again for a known name", n, asked.get())
        runBlocking { s3.close() }
    }

    /** Rule 3, through the app's own task path: a yes to "no company" is remembered, and the next session does not ask. */
    @Test fun rule3_aTaskAsksOnceAndRemembers() = withScope { scope ->
        default()
        s.brainConfig = brainConfig("fake:demo")
        val shots = s.screenshots.get()
        val call = scope.async { s.task("search for Jev", Mode.DryRun) }
        val q = question()
        assertEquals("To no company: this model runs on the phone.", main { q.names.text.toString() })
        Thread.sleep(1_000)
        assertEquals("screenshots before a yes", shots, s.screenshots.get())
        tap(q.allow)
        call.within(30_000)
        assertEquals(emptySet<String>(), Settings(ctx).consent.accepted())
        runBlocking { s.shutdown() }
        s.consentStore = Settings(ctx).consent
        val again = scope.async { s.task("search for Jev", Mode.DryRun) }
        again.within(30_000)
        assertNull("asked again", main { ov.question })
    }

    /**
     * Rule 3, with the brain's own safety checker (the other tests name a fake one): the checker's
     * company has no key in the app, so the brain checks offline and the question names the chosen
     * provider alone, on one line.
     */
    @Test fun rule3_theQuestionNamesOnlyTheChosenProvider() = withScope { scope ->
        default()
        s.brainConfig = JSONObject().put("data_dir", ctx.cacheDir.resolve("brain-test").path).toString()
        assertEquals("openrouter", Settings(ctx).provider)
        val call = scope.async { runCatching { s.task("search for Jev", Mode.DryRun) } }
        val q = question()
        val names = main { q.names.text.toString() }
        assertTrue(names, names.startsWith("• OpenRouter") && '\n' !in names)
        tap(q.cancel)
        call.within(30_000)
        noQuestion()
    }

    /** Rule 3: an Allow as the question appears (a second tap on Go, say) is not a yes; one after the settle time is. */
    @Test fun rule3_anAllowAsTheQuestionAppearsIsNotCounted() = withScope { scope ->
        val over = java.util.concurrent.atomic.AtomicBoolean()
        Device.onMain {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            // Clicks Allow in the main thread's first turn after the question is there.
            main.post(object : Runnable { override fun run() { if (!over.get()) ov.question?.allow?.performClick() ?: main.post(this) } })
        }
        try {
            val j = scope.async { ov.askConsent(listOf("OpenRouter"), listOf("OpenRouter")) }
            val q = question() // not there, when the click at once was a yes
            Thread.sleep(Tuning.CONFIRM_SETTLE_MS + 200)
            assertFalse("an Allow at once was counted", j.isCompleted)
            tap(q.allow)
            assertTrue(j.within())
            noQuestion()
        } finally {
            over.set(true)
        }
    }

    /** Rule 3: Cancel, Back, no answer and Stop are each a no, and the question closes. */
    @Test fun rule3_cancelBackNoAnswerAndStopAreNo() = withScope { scope ->
        fun ask() = scope.async { ov.askConsent(listOf("OpenRouter"), listOf("OpenRouter")) }
        // Cancel.
        ask().let { j -> tap(question().cancel); assertFalse(j.within()) }
        noQuestion()
        // Back: the question has the focus.
        ask().let { j ->
            val q = question()
            waitFor("the question focused", 5_000) { main { q.root.hasWindowFocus() }.takeIf { it } }
            shell("input keyevent KEYCODE_BACK")
            assertFalse(j.within())
        }
        noQuestion()
        // No answer.
        ov.consentWaitMs = 1_500
        val at = System.currentTimeMillis()
        ask().let { j -> question(); assertFalse(j.within()) }
        assertTrue(System.currentTimeMillis() - at >= 1_400)
        noQuestion()
        ov.consentWaitMs = Tuning.CONSENT_WAIT_MS
        // Stop, while a task holds it.
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            ask().let { j ->
                val q = question()
                assertFalse("the question covers Stop", Rect.intersects(onScreen(q.root), onScreen(ov.bubble.stop)))
                tap(ov.bubble.stop)
                assertFalse(j.within(3_000))
            }
            noQuestion()
        } finally {
            release()
        }
    }

    // ---- rule 7: Stop during the question -------------------------------------------------

    private fun stopDuringTheQuestion(press: () -> Unit) = withScope { scope ->
        default()
        s.brainConfig = brainConfig("fake:demo")
        val shots = s.screenshots.get()
        val call = scope.async { runCatching { s.task("search for Jev", Mode.DryRun) }.exceptionOrNull() }
        question()
        waitFor("Stop", 5_000) { stopShown().takeIf { it } }
        press()
        val e = call.within(5_000)
        assertTrue("the task went on after Stop: $e", e is SessionRefused)
        noQuestion()
        assertEquals("screenshots after Stop", shots, s.screenshots.get())
        assertNull("Stop gave consent", Settings(ctx).consent.accepted())
        waitFor("Stop gone", 10_000) { (!stopShown()).takeIf { it } }.let {}
    }

    @Test fun rule7_theStopButtonAnswersTheQuestionNo() = stopDuringTheQuestion { tap(ov.bubble.stop) }

    @Test fun rule7_volumeDownTwiceAnswersTheQuestionNo() = stopDuringTheQuestion {
        val t0 = android.os.SystemClock.uptimeMillis()
        val ev = { at: Long -> android.view.KeyEvent(at, at, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, 0) }
        assertFalse(s.onKeyEvent(ev(t0)))
        assertFalse(s.onKeyEvent(ev(t0 + Tuning.DOUBLE_PRESS_MS / 3)))
    }

    /** Rule 7: a Stop pressed while the task was still being set up answers the question to come: no, without showing it. */
    @Test fun rule7_aStopBeforeTheQuestionIsNo() {
        val release = runBlocking { ov.claimStop() }!!
        try {
            Device.onMain { ov.stopNow() }
            // A question that was shown would wait Tuning.CONSENT_WAIT_MS for its answer.
            assertFalse(runBlocking { withTimeout(5_000) { ov.askConsent(listOf("OpenRouter"), listOf("OpenRouter")) } })
            assertNull(main { ov.question })
        } finally {
            release()
        }
    }

    /** On a turned display the question and the task box fit: their buttons are on the screen, the words scroll, Stop is not covered. */
    @Test fun theQuestionAndTheBoxFitATurnedScreen() = withScope { scope ->
        default()
        val wm = s.getSystemService(WindowManager::class.java)
        val release = runBlocking { ov.claimStop() }!!
        try {
            waitFor("Stop", 5_000) { stopShown().takeIf { it } }
            val names = Settings.PROVIDERS.values.map { it.first }
            val j = scope.async { ov.askConsent(names, names) }
            question()
            Device.automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
            val d = waitFor("the turned display", 10_000) { wm.maximumWindowMetrics.bounds.takeIf { it.width() > it.height() } }
            Thread.sleep(Tuning.REFIT_SETTLE_MS + 1500)
            val q = question()
            val stop = onScreen(ov.bubble.stop)
            for (v in listOf(q.root, q.allow, q.cancel)) assertTrue("${onScreen(v)} off the screen $d", d.contains(onScreen(v)))
            assertFalse("the question covers Stop", Rect.intersects(onScreen(q.root), stop))
            tap(q.cancel)
            assertFalse(j.within())
            noQuestion()
            release()
            waitFor("Stop gone", 5_000) { (!stopShown()).takeIf { it } }
            // The task box (carried over from phase 6): it scrolls, and Go can be reached.
            Device.onMain { ov.openBox() }
            val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
            Thread.sleep(500)
            assertTrue("the box is not a scroller", box.root is ScrollView)
            assertTrue("${onScreen(box.root)} off the screen $d", d.contains(onScreen(box.root)))
            // Under the status bar: at the very top of a turned display its edge cut through the bar's icons (review of phase 13).
            val bar = wm.currentWindowMetrics.windowInsets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            assertTrue("the box ${onScreen(box.root)} is on the status bar, $bar px high", onScreen(box.root).top >= bar)
            Device.onMain { (box.root as ScrollView).fullScroll(View.FOCUS_DOWN) }
            Thread.sleep(500)
            assertTrue("Go ${onScreen(box.go)} is off ${onScreen(box.root)}", onScreen(box.root).contains(onScreen(box.go)))
        } finally {
            release()
            Device.onMain { ov.showBubble(false); ov.showBubble(true) }
            Device.automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
            Device.automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
            shell("settings put system user_rotation 0")
            waitFor("the display upright again", 10_000) { wm.maximumWindowMetrics.bounds.takeIf { it.height() > it.width() } }
            Thread.sleep(Tuning.REFIT_SETTLE_MS + 500)
        }
    }

    // ---- rule 9: keys ---------------------------------------------------------------------

    /** Rule 9: a key is kept encrypted (no plain copy in any file, none in the log), and read back by a store made anew. */
    @Test fun rule9_aKeyIsStoredEncryptedAndReadBack() {
        Keys(ctx).save(ENV, KEY)
        val file = File(ctx.noBackupFilesDir, "keys/$ENV")
        val bytes = file.readBytes()
        assertTrue("the stored bytes hold the key", indexOf(bytes, KEY.toByteArray()) < 0 && indexOf(bytes, MARKER.toByteArray()) < 0)
        // "Restart": a store object made anew; Keys keeps nothing in memory, and the Keystore key is looked up again.
        val again = Keys(ctx).read(ENV)
        assertTrue("not read back", again is Keys.Read.Key && again.text == KEY)
        assertEquals("Key(…)", again.toString())
        keyNowhere("stored")
        // A file that cannot be opened is no key, and nothing breaks.
        file.writeBytes(bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertEquals(Keys.Read.Unreadable, Keys(ctx).read(ENV))
        Keys(ctx).remove(ENV)
        assertEquals(Keys.Read.None, Keys(ctx).read(ENV))
    }

    /** Rule 9: the app's screen never shows a stored key again, keeps no copy in its field or its saved state, and removes it. */
    @Test fun rule9_theAppsScreenSavesAndRemovesAKey() {
        val a = app()
        val field = waitFor("the key field", 5_000) { main { a.keyField } }
        assertTrue(main { field.inputType == InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD && !field.isSaveEnabled && field.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO })
        Device.onMain { field.setText(KEY); a.saveKey!!.performClick() }
        assertTrue("the field still holds the key", main { field.text.isEmpty() }) // the key itself never in a message
        waitFor("saved", 5_000) { main { a.keyState?.text?.toString() }?.takeIf { it == "A key for OpenRouter is saved." } }
        assertNull("a saved key has a field", main { a.keyField })
        assertTrue((Keys(ctx).read(ENV) as? Keys.Read.Key)?.text == KEY)
        // Saved state: the activity is made again.
        scenario!!.recreate()
        var b: MainActivity? = null
        scenario!!.onActivity { b = it }
        waitFor("saved, after a restart", 5_000) { main { b!!.keyState?.text?.toString() }?.takeIf { it == "A key for OpenRouter is saved." } }
        keyNowhere("saved through the screen")
        Device.onMain { b!!.removeKey!!.performClick() }
        waitFor("removed", 5_000) { main { b!!.keyField } }
        assertFalse(Keys(ctx).saved(ENV))
    }

    /** Rule 9: the key goes to the brain's environment only (with FREEFALL_APP_KEYS naming it), lands in no file or log, and leaves with Remove. */
    @Test fun rule9_aKeyGivenToTheBrainLandsNowhereElse() = scripted("type #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        Keys(ctx).save(ENV, KEY)
        default()
        val done = java.util.concurrent.atomic.AtomicBoolean()
        s.hooks = object : Hooks by ov {
            override suspend fun consent(all: List<String>, new: List<String>) = true
            override fun task(update: freefall.core.TaskUpdated) { ov.task(update); if (update.state == "done") done.set(true) }
        }
        runBlocking { s.task("search for Jev", Mode.Background, thisApp = true) }
        assertTrue("the brain has not got the key", pyEnv(ENV) == KEY)
        assertEquals(ENV, pyEnv("FREEFALL_APP_KEYS"))
        waitFor("task done", 30_000) { done.get().takeIf { it } }
        keyNowhere("after a task")
        // Remove, as the screen does it: the brain stops and the key leaves its environment.
        Keys(ctx).remove(ENV)
        FreefallService.forgetKeys()
        assertTrue("the key is still in the brain's environment", pyEnv(ENV) == null) // the key itself never in a message
        assertNull(pyEnv("FREEFALL_APP_KEYS"))
    }

    /**
     * Phase 9: what the brain leaves in the app's data directory after a task, run with the app's own
     * configuration (no `data_dir`: the brain's `~/.freefall` is in the app's files folder). No file
     * written since the task began holds a picture (JPEG or PNG, raw or base64), the task's text or the
     * typed text. The files written are logged, path and size only, with the tag `Freefall`.
     */
    @Test fun theBrainKeepsNoScreenOrTextOnDisk() = scripted("type #1 \"$TYPED\"\npress #2\n---\ndone \"found\"") {
        val t = default()
        // The brain's modules are loaded before the clock starts: Chaquopy unpacks its native libraries
        // then, and their bytes are the APK's, not the task's.
        Python.getInstance().getModule("android_brain")
        val since = System.currentTimeMillis()
        s.hooks = object : Hooks by ov { override suspend fun consent(all: List<String>, new: List<String>) = true }
        s.brainConfig = JSONObject().put("provider", "fake:script").put("decider", "fake").toString()
        runBlocking { s.task(TASK, Mode.Background, thisApp = true) }
        waitFor("Results for $TYPED", 30_000) { Device.treeOf(s, t).any { it.says("Results for $TYPED") }.takeIf { it } }
        runBlocking { s.shutdown() } // the brain closes whatever it holds open
        val written = File(ctx.applicationInfo.dataDir).walkTopDown().filter { it.isFile && it.lastModified() >= since }.toList()
        Log.i("Freefall", "files written during a task: ${written.size}")
        written.forEach { Log.i("Freefall", "written during a task: ${it.path} ${it.length()} bytes") }
        val signs = listOf(
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), // JPEG
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), // PNG
            "/9j/".toByteArray(), "iVBORw0KGgo".toByteArray(), // the same two in base64
            TASK.toByteArray(), TYPED.toByteArray(),
        )
        val holding = written.filter { f -> f.exists() && f.readBytes().let { b -> signs.any { indexOf(b, it) >= 0 } } }
        assertTrue("files written during a task hold a picture or its text: ${holding.map { it.path }}", holding.isEmpty())
    }

    /** Rule 9: nothing goes to a backup or a device transfer, from any storage the app writes. */
    @Test fun rule9_nothingIsBackedUp() {
        assertEquals(0, ctx.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val sections = mutableMapOf<String, MutableSet<String>>()
        val x = ctx.resources.getXml(R.xml.data_extraction_rules)
        try {
            var section = ""
            while (x.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (x.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                when (x.name) {
                    "cloud-backup", "device-transfer" -> section = x.name
                    "include" -> fail("an include in $section")
                    "exclude" -> if (x.getAttributeValue(null, "path") == ".") sections.getOrPut(section) { mutableSetOf() } += x.getAttributeValue(null, "domain")
                }
            }
        } finally {
            x.close()
        }
        val all = setOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref")
        assertEquals(all, sections["cloud-backup"])
        assertEquals(all, sections["device-transfer"])
        // Where the app writes: settings in shared_prefs, keys in no_backup; both inside the data directory.
        Settings(ctx).mode = Mode.Guide
        Keys(ctx).save(ENV, KEY)
        assertTrue(File(ctx.applicationInfo.dataDir, "shared_prefs/${Settings.PREFS}.xml").isFile)
        assertTrue(File(ctx.applicationInfo.dataDir, "no_backup/keys/$ENV").isFile)
    }

    // ---- the missing key, Drive -----------------------------------------------------------

    /**
     * The brain's own safety checker on the phone, the offline one. Every other test that runs a
     * task names a fake checker; this one names none, and the scripted task still ends with the
     * result on screen.
     */
    @Test fun aTaskRunsUnderTheBrainsOwnChecker() = scripted("type #1 \"Jev\"\npress #2\n---\ndone \"found\"") {
        val t = default()
        var named: List<String>? = null
        s.hooks = object : Hooks by ov { override suspend fun consent(all: List<String>, new: List<String>) = true.also { named = all } }
        s.brainConfig = JSONObject().put("provider", "fake:script").put("data_dir", ctx.cacheDir.resolve("brain-test").path).toString()
        runBlocking { s.task("search for Jev", Mode.Background, thisApp = true) }
        waitFor("Results for Jev", 30_000) { Device.treeOf(s, t).any { it.says("Results for Jev") }.takeIf { it } }
        assertTrue("$named", named.isNullOrEmpty()) // no company is named: the checker is not a hosted one
    }

    /** A real provider with no key (none saved, or one that cannot be read) fails before any request: the bubble says where to paste it. */
    @Test fun aMissingKeyIsShownInTheBubble() {
        default()
        s.hooks = object : Hooks by ov { override suspend fun consent(all: List<String>, new: List<String>) = true }
        s.brainConfig = brainConfig(null) // the app's provider: OpenRouter, its default model
        assertEquals("openrouter", Settings(ctx).provider)
        assertFalse(Keys(ctx).saved(ENV))
        runBlocking { s.task("search for Jev", Mode.DryRun) }
        waitFor("the message", 30_000) { main { ov.caption }?.takeIf { it == MISSING } }
        runBlocking { s.shutdown() }
        // A key file that cannot be read.
        File(ctx.noBackupFilesDir, "keys").mkdirs()
        File(ctx.noBackupFilesDir, "keys/$ENV").writeBytes(ByteArray(40) { it.toByte() })
        runBlocking { s.task("search for Jev", Mode.DryRun) }
        waitFor("the message again", 30_000) { main { ov.caption }?.takeIf { it == MISSING } }
    }

    /** A provider with no default model and none entered: the brain does not start, and the bubble has its sentence without Python's class name. */
    @Test fun aProviderWithoutADefaultModelIsRefusedInPlainWords() {
        default()
        Settings(ctx).provider = "vercel"
        s.brainConfig = brainConfig(null)
        val j = main { ov.give("search for Jev", Mode.DryRun, false) }
        runBlocking { j.join() }
        waitFor("the refusal", 5_000) { main { ov.caption }?.takeIf { it == "This provider has no default model. Enter one in Settings > Models." } }
    }

    /** Drive needs the user's consent from the app's screen; without it the bubble says where to give it. */
    @Test fun driveIsRefusedWithoutConsent() {
        default()
        val j = main { ov.give("search for Jev", Mode.Drive, false) }
        runBlocking { j.join() }
        waitFor("the refusal", 5_000) { main { ov.caption }?.takeIf { it == Overlay.DRIVE_OFF } }
        val a = app()
        val sw = waitFor("the switch", 5_000) { main { a.driveSwitch } }
        assertFalse(main { sw.isChecked })
        Device.onMain { sw.isChecked = true }
        assertTrue(Settings(ctx).driveConsent && s.driveConsent)
        Device.onMain { sw.isChecked = false }
        assertFalse(Settings(ctx).driveConsent || s.driveConsent)
    }

    /**
     * Where a new user gives their first task: on this app's own screen, which no frame shows (rule 5).
     * The app's screen says where to go, and the bubble answers at once, in either scope, without
     * waiting for a picture that cannot come and before anything is asked.
     */
    @Test fun aTaskFromTheAppsOwnScreenSaysWhereToGo() {
        val a = app()
        val own = s.packageName
        waitFor("the app's window", 10_000) { s.readWindows()?.any { it.pkg == own && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.takeIf { it } }
        assertTrue(MainActivity.SERVICE_ON, "home screen" in MainActivity.SERVICE_ON && "bubble" in MainActivity.SERVICE_ON)
        waitFor("the status", 5_000) { main { a.status?.text?.toString() }?.takeIf { it == MainActivity.SERVICE_ON } }
        s.brainConfig = brainConfig("fake:demo")
        val t0 = System.nanoTime()
        val j = main { ov.give("search for Jev", Mode.DryRun, false) }
        runBlocking { j.join() }
        waitFor("the refusal", 5_000) { main { ov.caption }?.takeIf { it == FreefallService.OWN_SCREEN } }
        assertTrue("the refusal waited for a picture", (System.nanoTime() - t0) / 1_000_000 < Tuning.FIRST_FRAME_WAIT_MS)
        assertNull("the consent question was asked", main { ov.question })
        val e = runCatching { runBlocking { s.task("search for Jev", Mode.DryRun, thisApp = true) } }.exceptionOrNull()
        assertEquals(FreefallService.OWN_SCREEN, e?.message)
    }

    /**
     * The model belongs to the chosen provider: another offered provider's model is refused with a
     * sentence; any other colon is part of the name; a provider without a default needs a model.
     */
    @Test fun aModelMustBeFromTheChosenProvider() {
        assertEquals("gpt-x", Settings.checkModel("openai", "openai:gpt-x").getOrThrow())
        assertEquals("anthropic/claude-x", Settings.checkModel("openrouter", "anthropic/claude-x").getOrThrow())
        assertEquals("", Settings.checkModel("openai", " ").getOrThrow())
        assertEquals("That is a model from Anthropic. Pick Anthropic above first.",
            Settings.checkModel("openai", "anthropic:claude-x").exceptionOrNull()!!.message)
        assertTrue(Settings.checkModel("openrouter", "Anthropic:claude-x").isFailure)
        // Not an offered provider in front: the whole text is the model's name, under the chosen provider.
        assertEquals("meta/llama-x:free", Settings.checkModel("openrouter", "meta/llama-x:free").getOrThrow())
        assertEquals("meta/llama-x:free", Settings.checkModel("openrouter", "OpenRouter:meta/llama-x:free").getOrThrow())
        assertEquals("ft:gpt-x:org::id", Settings.checkModel("openai", "ft:gpt-x:org::id").getOrThrow())
        assertEquals("fake:demo", Settings.checkModel("openai", "fake:demo").getOrThrow())
        assertEquals("Vercel AI Gateway has no default model. Enter one.", Settings.checkModel("vercel", " ").exceptionOrNull()!!.message)
        assertEquals("anthropic/claude-x", Settings.checkModel("vercel", "vercel:anthropic/claude-x").getOrThrow())
        for (p in Settings.PROVIDERS.keys - "vercel") assertEquals("", Settings.checkModel(p, "").getOrThrow())
        assertTrue(Settings.checkModel("openai", "gpt x").isFailure)
        assertFalse("local" in Settings.PROVIDERS || "demo" in Settings.PROVIDERS || "fake" in Settings.PROVIDERS)
    }

    // ---- rule 5 and rule 9: the app's own screen during a Whole phone task --------------------

    /**
     * Rules 5 and 9: with the app's screen in front, a Whole phone task makes no frame (the screen
     * fills the display), a frame with the keyboard up shows it black, no node of it reaches the brain, a tap on it is refused, nothing is typed while its key field has the focus,
     * and the keyboard is black meanwhile.
     */
    @Test fun rule5_theAppsScreenIsNeverSeenOrTouched() = withScope { scope ->
        val a = app()
        val own = s.packageName
        waitFor("the app's window", 10_000) { s.readWindows()?.any { it.pkg == own && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.takeIf { it } }
        val field = waitFor("the key field", 5_000) { main { a.keyField } }
        val decor = onScreen(main { a.window.decorView })
        val middle = Rect(decor.left, decor.top + decor.height() / 4, decor.right, decor.top + decor.height() / 2)
        // A Whole phone session, as the brain sees it.
        val brain = Brain()
        val sc = Screen(s, null)
        val yes = object : Hooks { override suspend fun consent(all: List<String>, new: List<String>) = true }
        val session = Session(SessionConfig(brain.token, 1080, 2400, Mode.Drive, null, true), brain, sc, sc, Hands(s, null), yes, object : ConsentStore {
            override fun accepted(): Set<String>? = null
            override fun remember(names: Set<String>) {}
        }, scope)
        runBlocking { session.start() }
        // The app's window fills the display (edge to edge), so Whole phone has nothing left to show:
        // no frame at all, the strictest form of "black".
        repeat(3) { assertFalse("a frame of the app's screen went out", runBlocking { session.captureOnce() }) }
        val words = listOf("Models", "API key", "Accessibility service", "Open accessibility settings", "The task box", "Let Drive")
        // Touches on it are refused.
        val h = Hands(s, null)
        refused("off_target_window") { runBlocking { h.perform(Gesture.Tap(middle.exactCenterX().toDouble(), middle.exactCenterY().toDouble()), Mode.Drive) } }
        // The key field with the focus and the keyboard up: nothing typed. A full-display window hides
        // the keyboard's area too; to see what a frame holds when other windows show (split screen,
        // a smaller window), the app's window is made the top half: the keyboard and the app are black.
        Device.onMain {
            field.requestFocus()
            a.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }
        val keyboard = {
            waitFor("the keyboard", 10_000) {
                s.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { w -> Rect().also(w::getBoundsInScreen) }?.takeIf { !it.isEmpty }
            }
        }
        keyboard()
        assertTrue(main { field.hasFocus() })
        refused("off_target_window") { runBlocking { h.perform(Gesture.TypeText("x"), Mode.Drive) } }
        assertEquals("", main { field.text.toString() })
        assertFalse("a frame with the keyboard over the full app went out", runBlocking { session.captureOnce() })
        Device.onMain {
            a.window.setGravity(android.view.Gravity.TOP)
            a.window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, decor.height() / 2)
        }
        assertTrue(main { field.hasFocus() })
        Thread.sleep(500)
        waitFor("a frame with the keyboard", 15_000) { runBlocking { session.captureOnce() }.takeIf { it } }
        val withKeys = Device.picture(Device.grabFrame(sc))
        val ime = keyboard()
        Log.i(TAG, "verify: keyboard at $ime, app window ${onScreen(main { a.window.decorView })}")
        assertTrue("the keyboard $ime is not black", withKeys.allBlack(ime))
        assertTrue("the app's screen $middle is not black", withKeys.allBlack(middle))
        val nodes = runBlocking { sc.tree() }.flatMap(Device::flatten).filter { n -> words.any { n.says(it) } }
        assertTrue("own nodes in the table: $nodes", nodes.isEmpty())
        val sent = brain.texts.toList().filter { t -> words.any { t.contains(it) } }
        assertTrue("own words went to the brain: $sent", sent.isEmpty())
        runBlocking { session.close() }
    }

    // ---- phase 10: longer tasks, the last task ---------------------------------------------

    /** The running brain's limits, as android_brain keeps its Config. */
    private fun limits(): Pair<Double, Int> {
        val c = Python.getInstance().getModule("android_brain")["_config"]!!
        return c["max_seconds"]!!.toDouble() to c["max_turns"]!!.toInt()
    }

    /**
     * Longest task: 2 minutes adds nothing (the brain's own 120 s and turns), 5 and 15 minutes give
     * minutes x 60 s and minutes x 8 turns; a value the test sets in brainConfig wins; a change restarts the brain.
     */
    @Test fun theBrainIsStartedWithTheChosenTaskLength() {
        assertEquals(5, Settings(ctx).longestTask)
        s.brainConfig = brainConfig("fake:demo")
        val ports = mutableListOf<Int>()
        for ((minutes, want) in listOf(2 to (120.0 to 0), 5 to (300.0 to 40), 15 to (900.0 to 120))) {
            Settings(ctx).longestTask = minutes
            ports += runBlocking { s.startedBrain() }.port
            assertEquals("$minutes minutes", want, limits())
        }
        assertEquals("the same brain ran for every length: $ports", 3, ports.toSet().size)
        assertEquals("an unchanged length restarted the brain", ports.last(), runBlocking { s.startedBrain() }.port)
        s.brainConfig = JSONObject(brainConfig("fake:demo")).put("max_seconds", 30).toString()
        runBlocking { s.startedBrain() }
        assertEquals(30.0 to 120, limits())
    }

    /**
     * Rule 14: the last task's record is in the service's memory: its lines with their results, typed
     * text masked; it is in no file of the app and not in the system log; the app's screen shows it,
     * copies it, and Clear forgets it.
     */
    @Test fun rule14_theLastTaskIsInMemoryOnlyAndCanBeCleared() = scripted("type #1 \"$LAST_TYPED\"\npress #2\n---\ndone \"found\"") {
        val t = default()
        s.lastTask = null
        val done = java.util.concurrent.atomic.AtomicBoolean()
        s.hooks = object : Hooks by ov {
            override suspend fun consent(all: List<String>, new: List<String>) = true
            override fun task(update: freefall.core.TaskUpdated) { ov.task(update); if (update.state == "done") done.set(true) }
        }
        runBlocking { s.task(LAST_TASK, Mode.Background, thisApp = true) }
        waitFor("task done", 30_000) { done.get().takeIf { it } }
        val text = waitFor("the record ended", 5_000) { s.lastTask?.text()?.takeIf { "Ended:" in it } }
        Log.i(TAG, "verify: the last task record has ${text.lines().size} lines")
        assertTrue(text, text.startsWith("Freefall 0.2, background, This app"))
        assertTrue(text, "Request: $LAST_TASK" in text)
        assertTrue(text, "type #1 \"…\" (${LAST_TYPED.length} chars): ok" in text)
        assertTrue(text, "press #2: ok" in text)
        assertTrue(text, "Ended: the task done, after " in text)
        assertFalse("typed text in the record", LAST_TYPED in text)
        // Nowhere on disk, nowhere in the log: neither the request nor the typed text.
        runBlocking { s.shutdown() }
        for (w in listOf(LAST_TASK, LAST_TYPED)) {
            // The test's own script for the fake brain holds the typed word; it is the test's file, not the app's.
            val found = filesHolding(w).filterNot { it.endsWith("/fake-script.txt") }
            assertTrue("'$w' is in $found", found.isEmpty())
            assertFalse("'$w' is in logcat", inLogcat(w))
        }
        // The app's screen: shown, copied on Copy, gone on Clear.
        val a = app()
        assertEquals(text, main { a.lastTask!!.text.toString() })
        val clip = a.getSystemService(android.content.ClipboardManager::class.java)
        try {
            tapButton(a, "Copy")
            assertEquals(text, waitFor("the copy", 5_000) { main { clip.primaryClip?.getItemAt(0)?.text?.toString() } })
            tapButton(a, "Clear")
            assertNull(s.lastTask)
            assertEquals("No task since Freefall's service started.", main { a.lastTask!!.text.toString() })
        } finally {
            Device.onMain { clip.clearPrimaryClip() }
        }
    }

    /**
     * Rule 14, phase 12: the messages Freefall remembers (typed tasks here) are in the service's memory only: in
     * no file of the app and not in the system log. The app's screen lists them, and Forget clears them.
     */
    @Test fun rule14_rememberedMessagesAreInMemoryOnlyAndForgetClearsThem() = withScope { scope ->
        default()
        runBlocking { s.forget() }
        s.brainConfig = brainConfig("fake:demo")
        val first = "find the $RUN_WORD folder"; val second = "now the same for $LAST_TYPED"
        for (m in listOf(first, second)) {
            val call = scope.async { s.task(m, Mode.DryRun) }
            val until = System.currentTimeMillis() + 30_000
            while (!call.isCompleted && System.currentTimeMillis() < until) {
                main { ov.question }?.let { tap(it.allow); Thread.sleep(1_000) }
                Thread.sleep(200)
            }
            call.within(1_000)
        }
        assertEquals(listOf(first, second), s.memory.all())
        runBlocking { s.shutdown() }
        for (w in listOf(first, second)) {
            assertTrue("'$w' is in ${filesHolding(w)}", filesHolding(w).isEmpty())
            assertFalse("'$w' is in logcat", inLogcat(w))
        }
        val a = app()
        assertEquals("\u2022 $first\n\u2022 $second", main { a.remembered!!.text.toString() })
        tapButton(a, "Forget")
        waitFor("forgotten", 5_000) { main { a.remembered!!.text.toString() }.takeIf { it == "Nothing." } }
        assertTrue(s.memory.all().isEmpty())
    }

    /**
     * Phase 12: Keep listening goes on only after the yes to its text, which says that the last 10 messages go to
     * the model provider; once given, the switch and the task box's quick switch turn it on and off. The two words
     * are checked before they are kept. A fake recogniser listens: never the real one in a kept test.
     */
    @Test fun keepListeningNeedsTheYesAndTheWordsAreChecked() {
        // The fake needs no microphone: the suite runs this class before VoiceTest, which grants it.
        val realMic = ov.micAllowed
        Device.onMain { ov.micAllowed = { true }; ov.recogniser = object : freefall.core.Recogniser {
            override fun available() = true
            override suspend fun listen(enough: kotlinx.coroutines.Deferred<Unit>): String { kotlinx.coroutines.delay(500); return "" }
        } }
        try {
            val a = app()
            val sw = main { a.listenSwitch!! }
            assertFalse(main { sw.isChecked })
            Device.onMain { sw.performClick() }
            assertFalse("on without the yes", main { sw.isChecked } || Settings(ctx).alwaysListen)
            assertEquals(View.VISIBLE, main { a.listenConsent!!.visibility })
            assertTrue(MainActivity.LISTEN_TEXT.contains("goes to your model provider, together with the last 10 things you asked it") &&
                MainActivity.LISTEN_TEXT.contains("Typed tasks are remembered too."))
            Device.onMain { a.listenYes!!.performClick() }
            assertTrue(main { sw.isChecked } && Settings(ctx).alwaysListen && Settings(ctx).listenAccepted)
            waitFor("the loop's microphone open", 5_000) { main { ov.loopOpen }.takeIf { it } }
            Device.onMain { sw.performClick() }
            assertFalse(Settings(ctx).alwaysListen)
            waitFor("the loop's microphone closed", 5_000) { (!main { ov.loopOpen }).takeIf { it } }
            Device.onMain { sw.performClick() } // the yes is kept: on at once
            assertTrue(main { sw.isChecked } && Settings(ctx).alwaysListen)
            // The words.
            fun save(work: String, stop: String): String { Device.onMain { a.workWord!!.setText(work); a.stopWord!!.setText(stop); a.saveWords!!.performClick() }; return main { a.wordsNote!!.text.toString() } }
            assertEquals("A word cannot be empty.", save("", "stop"))
            assertEquals("A word needs at least one letter.", save("freefall", "123"))
            assertEquals("The two words must differ.", save("Stop!", "stop"))
            assertEquals(freefall.core.Words(), Settings(ctx).words)
            assertEquals("Saved.", save("computer", "halt"))
            assertEquals(freefall.core.Words("computer", "halt"), Settings(ctx).words)
            scenario?.close(); scenario = null
            // The task box's quick switch, once the yes was given.
            default()
            Device.onMain { ov.openBox() }
            val box = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
            val quick = box.listen!!
            assertTrue(main { quick.isChecked })
            Device.onMain { quick.performClick() }
            assertFalse(Settings(ctx).alwaysListen)
            waitFor("the loop's microphone closed", 5_000) { (!main { ov.loopOpen }).takeIf { it } }
            Device.onMain { ov.closeBox() }
        } finally {
            Settings(ctx).alwaysListen = false
            ov.keepListening()
            waitFor("the loop's microphone closed", 5_000) { (!main { ov.loopOpen }).takeIf { it } }
            Device.onMain { ov.recogniser = AndroidRecogniser(s); ov.micAllowed = realMic }
        }
    }

    // ---- Phase 13: the look ---------------------------------------------------------------

    /**
     * Phase 13: every pair of words and what lies under them keeps at least 4.5 to 1 (WCAG AA), in the light
     * palette and the dark one, from the colour values the app and the overlay use. A see-through colour is
     * laid over what it lies on first. The marks on the drop are shapes, not words, and are not here.
     */
    @Test fun everyTextColourKeepsItsContrast() {
        fun palette(night: Boolean) = ctx.createConfigurationContext(android.content.res.Configuration(ctx.resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
        })
        fun over(top: Int, under: Int): Int {
            val a = (top ushr 24) / 255.0
            fun ch(shift: Int) = ((top shr shift and 0xFF) * a + (under shr shift and 0xFF) * (1 - a)).toInt()
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        fun lum(c: Int) = listOf(16, 8, 0).map { sh -> (c shr sh and 0xFF) / 255.0 }
            .map { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
            .let { 0.2126 * it[0] + 0.7152 * it[1] + 0.0722 * it[2] }
        fun ratio(a: Int, b: Int) = (maxOf(lum(a), lum(b)) + 0.05) / (minOf(lum(a), lum(b)) + 0.05)
        val failed = mutableListOf<String>()
        for (night in listOf(false, true)) {
            val p = palette(night)
            fun c(id: Int) = p.getColor(id)
            val surface = c(R.color.surface); val sunken = c(R.color.surfaceSunken)
            val pairs = listOf(
                "ink on surface" to (c(R.color.ink) to surface),
                "ink2 on surface" to (c(R.color.ink2) to surface),
                "ink on sunken" to (c(R.color.ink) to sunken),
                "ink2 on sunken" to (c(R.color.ink2) to sunken),
                "ink on a plain button on surface" to (c(R.color.ink) to over(c(R.color.hairlineStrong), surface)),
                "ink on a plain button on sunken" to (c(R.color.ink) to over(c(R.color.hairlineStrong), sunken)),
                "onCanopy on canopy" to (c(R.color.onCanopy) to c(R.color.canopy)),
                "onCanopy on landed" to (c(R.color.onCanopy) to c(R.color.landed)),
                "white on Stop" to (0xFFFFFFFF.toInt() to Overlay.STOP),
            )
            for ((name, pair) in pairs) {
                val r = ratio(pair.first, pair.second)
                Log.i(TAG, "verify: contrast ${if (night) "dark" else "light"} $name ${"%.2f".format(r)}")
                if (r < 4.5) failed += "${if (night) "dark" else "light"} $name ${"%.2f".format(r)}"
            }
        }
        assertTrue("under 4.5 to 1: $failed", failed.isEmpty())
    }

    /**
     * Phase 13: no view that takes a touch is under 48 dp either way, in every Freefall window (the bubble, Stop,
     * the pill, the task box, the consent question) and on the app's screens (the disclosure, the settings with
     * the Keep listening text open).
     */
    @Test fun everyTouchTargetIsAtLeast48dp() = withScope { scope ->
        val least = (Tuning.TOUCH_DP * ctx.resources.displayMetrics.density).toInt()
        val small = mutableListOf<String>()
        var seen = 0
        fun walk(v: View) {
            if (!v.isShown) return
            if (v.isClickable || v.isLongClickable) {
                seen++
                if (v.width < least || v.height < least) small += "${v.javaClass.simpleName} '${(v as? android.widget.TextView)?.text ?: v.contentDescription}' ${v.width}x${v.height}"
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        fun check(v: View) = Device.onMain { walk(v) }
        val release = runBlocking { ov.claimStop() }!!
        waitFor("Stop", 5_000) { stopShown().takeIf { it } }
        check(ov.bubble.root); check(ov.bubble.stop)
        val asked = scope.async { ov.confirm("Press Search", 30.0) }
        val p = waitFor("the pill", 5_000) { main { ov.pill }?.takeIf { up(it.root) } }
        check(p.root)
        Device.onMain { p.cancel.performClick() }
        asked.within()
        release()
        waitFor("Stop gone", 5_000) { (!stopShown()).takeIf { it } }
        Thread.sleep(300) // the first moments after Stop goes ("Device facts")
        Device.onMain { ov.openBox() }
        val b = waitFor("the box", 5_000) { main { ov.box }?.takeIf { up(it.root) } }
        check(b.root)
        Device.onMain { ov.closeBox() }
        val consent = scope.async { ov.askConsent(listOf("Demo"), listOf("Demo")) }
        val q = question()
        check(q.root)
        Device.onMain { q.cancel.performClick() }
        assertFalse(consent.within())
        val d = launch()
        waitFor("the disclosure", 5_000) { main { d.agree }?.takeIf { up(it) } }
        check(d.window.decorView)
        scenario?.close(); scenario = null
        val a = app()
        waitFor("the settings", 5_000) { main { a.status }?.takeIf { up(it) } }
        Device.onMain { a.listenSwitch!!.performClick() } // the Keep listening text and its yes; nothing turns on
        assertEquals(View.VISIBLE, main { a.listenConsent!!.visibility })
        check(a.window.decorView)
        Log.i(TAG, "verify: touch targets looked at $seen, under 48 dp ${small.size}")
        assertTrue("under 48 dp: $small", small.isEmpty())
    }

    private fun tapButton(a: MainActivity, label: String) = Device.onMain {
        val found = arrayListOf<View>()
        a.window.decorView.findViewsWithText(found, label, View.FIND_VIEWS_WITH_TEXT)
        found.filterIsInstance<android.widget.Button>().single { it.text == label }.performClick()
    }
}
