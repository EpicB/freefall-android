package freefall.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.core.ConsentStore
import freefall.core.Hooks
import freefall.core.LoopbackTransport
import freefall.core.Mode
import freefall.core.Remembered
import freefall.core.Session
import freefall.core.SessionConfig
import freefall.core.TaskUpdated
import android.view.WindowManager
import java.security.SecureRandom
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The accessibility service: the only way this app sees the screen (Phase 4) and acts (Phase 5).
 * It does nothing by itself. A screenshot is taken only while someone runs [runCaptures]
 * (rule 3), and [screenshots] counts every one requested.
 *
 * Reach it as [FreefallService.connected]: the instance once the system has connected it, null
 * otherwise. The tests run in this process and use the same field.
 *
 * The system makes a new instance every time the service is turned on. A session ends with its
 * instance; the embedded brain is one per process and serves the next instance too.
 */
class FreefallService : AccessibilityService() {
    companion object {
        private const val TAG = "Freefall"
        /** The answer to a task given while this app's own screens fill the display (see begin). */
        internal const val STEER_LATE = "The task did not stop in time, so what you added was not given. Say it again."
        internal const val OWN_SCREEN = "Freefall does not look at its own screen. Go to the home screen or the app you want help with, then give the task again."
        private val current = MutableStateFlow<FreefallService?>(null)
        val connected: StateFlow<FreefallService?> = current

        // One Python and one android_brain per process, so the running brain belongs to the process
        // and not to a service instance. brainLock guards it and every call into android_brain.
        private val brainLock = Any()
        private var brain: Brain? = null

        /**
         * A key was removed: the brain stops now, which takes every key out of its environment
         * (android_brain.stop). A task that runs ends with it. Any thread but the main one.
         */
        /**
         * Phase 10: the brain's overrides with the longest task the user chose: `max_seconds` and
         * `max_turns` (8 a minute), none for 2 minutes (the brain's own 120 s). A value in `config` (tests) wins.
         */
        internal fun withLimits(config: String, minutes: Int): String {
            val o = org.json.JSONObject(config)
            if (minutes > 2) {
                if (!o.has("max_seconds")) o.put("max_seconds", minutes * 60)
                if (!o.has("max_turns")) o.put("max_turns", minutes * 8)
            }
            return o.toString()
        }

        fun forgetKeys() = synchronized(brainLock) {
            brain = null
            if (Python.isStarted()) Python.getInstance().getModule("android_brain").callAttr("stop")
        }
    }

    internal class Brain(val config: List<Any?>, val port: Int, val token: String)

    /** Screenshots requested from the platform by this instance: one per window and try. */
    val screenshots = AtomicInteger()

    /** When this instance last requested a screenshot (uptime ms). */
    @Volatile internal var lastScreenshotAt = 0L

    /**
     * Rectangles of this app's own widgets in screen pixels (Phase 6 sets them as it shows and
     * moves them). The visible scope cuts them out, also before the window list shows the window.
     */
    @Volatile var ownRects: List<Rect> = emptyList()

    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val capturing = AtomicBoolean(false)

    override fun onServiceConnected() {
        // One source for the debounce: the config's value is replaced by Tuning's.
        serviceInfo = serviceInfo.apply { notificationTimeout = Tuning.EVENT_DEBOUNCE_MS }
        val settings = Settings(this)
        overlay = Overlay(this).also {
            it.start()
            // Rule 3 and the disclosure: no bubble before the user agreed to what Freefall does.
            it.showBubble(settings.disclosureAccepted)
            hooks = asking(it)
        }
        consentStore = settings.consent
        driveConsent = settings.driveConsent
        current.value = this
    }

    /**
     * The bubble, the pill, Stop and the ink layer (Phase 6); main thread. Tests may replace it (close
     * the old one first). Stop goes through it, never through [hooks], which tests replace.
     */
    @Volatile internal var overlay: Overlay? = null

    /** The overlay's hooks with its consent question (rule 3): the app's own wiring, which tests set again. */
    internal fun asking(o: Overlay): Hooks = object : Hooks by o {
        override suspend fun consent(all: List<String>, new: List<String>) = o.askConsent(all, new)
    }

    /** The user's consent to Drive, which [Overlay]'s task box passes on (Settings; the app's screen sets it). */
    @Volatile var driveConsent = false

    private var lastVolumeDown = 0L

    /** Volume Down twice within [Tuning.DOUBLE_PRESS_MS] is Stop while a task runs. Observed only: the volume still changes. */
    public override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val t = event.eventTime
            // While Stop shows: also while the consent question is open, before any frame.
            if (t - lastVolumeDown <= Tuning.DOUBLE_PRESS_MS && (captures?.isActive == true || overlay?.stopShowing == true)) {
                lastVolumeDown = 0L
                Log.i(TAG, "Stop: Volume Down twice")
                overlay?.stopNow() ?: scope.launch { stop() }
            } else {
                lastVolumeDown = t
            }
        }
        return false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only a nudge for the trigger; the event's own content is never read or kept.
        changes.trySend(Unit)
    }

    override fun onInterrupt() {}

    /** The display turned or changed size: the overlay's windows go back inside it (rule 7: Stop stays on screen). */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.refit()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        current.compareAndSet(this, null)
        return super.onUnbind(intent)
    }

    @OptIn(DelicateCoroutinesApi::class)
    override fun onDestroy() {
        current.compareAndSet(this, null)
        gone = true
        overlay?.close() // its windows, and every task() it started that is still being set up
        overlay = null
        scope.cancel() // frames and commands end here
        // ponytail: the one coroutine that outlives this instance. It closes the open session's socket,
        // which the cancelled scope does not do (the session's read loop just ends). It waits for a task()
        // call that still holds the lock, such as one whose consent question is open. If that wait ever
        // matters, make `:core`'s Session close its socket when its scope is cancelled.
        GlobalScope.launch { lock.withLock { open?.session?.close(); open = null } }
        super.onDestroy()
    }

    // ---- the task API (Phase 5): Phase 6's UI and Phase 7's settings call these ----------------

    /** The UI's hooks (Phase 6). Until set, every consent and confirmation is no. */
    @Volatile var hooks: Hooks = object : Hooks {}

    /** Remembered consent (Phase 7). Until set, nothing is remembered. */
    @Volatile var consentStore: ConsentStore = object : ConsentStore {
        override fun accepted(): Set<String>? = null
        override fun remember(names: Set<String>) {}
    }

    /**
     * The brain's config overrides, a JSON object (tests). A change restarts the brain at the next task,
     * as does a change of the provider, the model or a key in [Settings] and [Keys].
     */
    @Volatile var brainConfig: String = "{}"

    /**
     * Phase 10: the last task given, for MainActivity's "Last task". In this process's memory only: never
     * written to disk or the log, never sent anywhere (rule 14). Clear sets it to null.
     */
    @Volatile var lastTask: LastTask? = null

    /**
     * Phase 12: the last 10 messages given to Freefall (typed, spoken, steers), sent with each new task's text as
     * `memory.set`. In this process's memory only (rule 14); Forget clears it ([forget]).
     */
    val memory = Remembered()

    /** Phase 12: the latest task's parts (the request, then each steer's addition), with its mode and scope, for a steer. */
    private class Given(val parts: List<String>, val mode: Mode, val thisApp: Boolean)
    @Volatile private var given: Given? = null

    private val version: String by lazy { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    @Volatile private var gone = false // destroyed: the system never connects this instance again
    private var open: Open? = null
    @Volatile private var captures: Job? = null

    private class Open(val key: List<Any?>, val session: Session, val watch: Watch, val screen: Screen)

    /** Busy or idle, from the brain's labels and task updates; null while it has not reacted to the latest text. */
    private inner class Watch : Hooks {
        val busy = MutableStateFlow<Boolean?>(null)
        @Volatile var ended = false
        override fun label(label: String, detail: String?) {
            hooks.label(label, detail)
            when (label) {
                "Thinking", "Working" -> busy.value = true
                // An idle label from before the text (it can come around it) is not the end.
                "Listening", "Paused" -> busy.compareAndSet(true, false)
            }
        }
        override fun task(update: TaskUpdated) {
            hooks.task(update)
            when (update.state) {
                "active", "queued" -> busy.value = true
                else -> record?.ended("the task ${update.state}")
            }
        }
        /** Phase 10: the task this text started, for the user's "Last task". */
        @Volatile var record: LastTask? = null
        override fun say(text: String) { record?.add("say \"$text\""); hooks.say(text) }
        override fun ran(line: String, error: String?) { record?.add("${LastTask.masked(line)}: ${error ?: "ok"}"); hooks.ran(line, error) }
        override fun error(code: String, message: String) {
            record?.ended("error $code: $message")
            hooks.error(code, message)
            // The brain refused the text (no key, an empty task): no task started, so no label follows.
            busy.compareAndSet(null, false)
        }
        override fun ink(mark: freefall.core.Ink) = hooks.ink(mark)
        override suspend fun confirm(summary: String, countdownS: Double) = hooks.confirm(summary, countdownS)
        override suspend fun consent(all: List<String>, new: List<String>) = hooks.consent(all, new)
        override fun closed(reason: String) {
            record?.ended("the session ended: $reason")
            ended = true
            busy.value = false
            scope.launch { lock.withLock { if (open?.watch === this@Watch) open = null } }
            hooks.closed(reason)
        }
    }

    private fun alive() = check(!gone) { "the accessibility service is off" }

    /**
     * Gives the brain a task. A new session when mode, scope, target or brain changed, else the open
     * one. This app scope (`thisApp`) binds the app in front now. Throws SessionRefused when the
     * brain is not ours or consent is no; IllegalStateException when This app finds no app in front
     * or the service is off, in Background or Drive when the Stop button cannot be shown (rule 7), and
     * when no picture of the screen can be made (the message says why).
     * Stop shows from here until the task's frames end, whoever gave the task. A call that is
     * cancelled (the user backs out of the consent question) leaves no session open. A text the brain refuses, such as one given while a task runs, comes
     * back through [Hooks.error] and leaves the running task as it is.
     */
    suspend fun task(
        text: String, mode: Mode = Mode.DryRun, thisApp: Boolean = false, driveConsent: Boolean = false, spoken: Boolean = false,
        parts: List<String> = listOf(text),
    ): Unit = lock.withLock {
        val record = LastTask("Freefall $version, ${mode.wire}, ${if (thisApp) "This app" else "Whole phone"}", text)
        lastTask = record
        given = Given(parts, mode, thisApp)
        try { given(text, mode, thisApp, driveConsent, spoken, record) } catch (e: Exception) { record.ended("not started: ${e.message}"); throw e }
        // Remembered once it went to the brain; the text it went with held only the earlier ones.
        memory.add(parts.last())
    }

    private suspend fun given(text: String, mode: Mode, thisApp: Boolean, driveConsent: Boolean, spoken: Boolean, record: LastTask) {
        alive()
        // Rule 7: Stop shows while the task runs, in every mode, and an acting mode needs it.
        val release = overlay?.claimStop()
        if (release == null && (mode == Mode.Background || mode == Mode.Drive)) throw IllegalStateException("the Stop button cannot be shown, so $mode is off")
        var handed = false
        try {
            handed = begin(text, mode, thisApp, driveConsent, spoken, record, release ?: {})
        } finally {
            if (!handed) release?.invoke()
        }
    }

    /** [task] with its Stop claim; true once the claim went to the task's frame loop, which releases it when it ends. */
    private suspend fun begin(text: String, mode: Mode, thisApp: Boolean, driveConsent: Boolean, spoken: Boolean, record: LastTask, release: () -> Unit): Boolean {
        // Where a new user gives their first task: on this app's own screen. It fills the display and no
        // frame shows it (rule 5), so no picture can come: say what to do at once, in either scope, before
        // the brain starts and consent is asked.
        val whole = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        if (readWindows()?.let { visibleScope(it, whole, packageName, null, ownRects).region.isEmpty } == true) throw IllegalStateException(OWN_SCREEN)
        val target = if (thisApp) frontTarget() ?: throw IllegalStateException("no app in front to limit the task to") else null
        val b = startedBrain()
        alive()
        val key = listOf(mode, target, driveConsent, b.token)
        captures?.cancelAndJoin() // one capture loop per text, and none left on a session that is replaced
        val o = open?.takeIf { it.key == key && !it.watch.ended } ?: run {
            open?.session?.close()
            open = null
            val display = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val watch = Watch()
            val screen = Screen(this, target)
            val session = Session(
                SessionConfig(b.token, display.width(), display.height(), mode, target?.label, driveConsent, heldMaxMs = Tuning.HELD_MAX_MS),
                LoopbackTransport(b.port), screen, screen, Hands(this, target), watch, consentStore, scope,
            )
            // Also when this call is cancelled while the user is asked for consent: no session stays open.
            try { session.start() } catch (e: Exception) { withContext(NonCancellable) { session.close() }; throw e }
            Open(key, session, watch, screen).also { open = it }
        }
        val first = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<Unit>()
        val frames = scope.launch {
            val loop = launch {
                runCaptures {
                    // A frame that cannot be taken is a missing frame, not the end of the app.
                    val ok = try { o.session.captureOnce() } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        Log.w(TAG, "no frame", e)
                        o.screen.why = e.toString()
                        false
                    }
                    if (ok) first.complete(Unit)
                    ok
                }
            }
            sent.await() // the quiet times count from the text, not from the wait for the first frame
            untilIdle(o.watch)
            loop.cancel()
        }
        captures = frames
        frames.invokeOnCompletion { release() }
        try {
            val seen = o.session.stopped || withTimeoutOrNull(Tuning.FIRST_FRAME_WAIT_MS) { first.await() } != null
            alive()
            // With no picture the brain can only answer that it has none, in the Mac's words ("needs Screen
            // Recording"). The reason is known here: the text stays, and the user reads why.
            if (!seen) throw IllegalStateException("No picture of the screen: ${o.screen.why ?: "none came in ${Tuning.FIRST_FRAME_WAIT_MS / 1000} s"}.")
            // null: no reaction yet to this text. A busy brain stays busy: it refuses the text, and it
            // sends a label only when the label changes, so none would follow.
            o.watch.busy.compareAndSet(false, null)
            o.watch.record = record
            o.session.sendText(text, spoken, memory.text())
            sent.complete(Unit)
        } finally {
            if (!sent.isCompleted) frames.cancel() // no text went out: no frames either
        }
        return true
    }

    /** Frames run until the brain has been idle for a moment, or never reacts to the text, or the session ends. */
    private suspend fun untilIdle(w: Watch) {
        while (!w.ended) {
            val seen = w.busy.value
            if (seen == true) { w.busy.first { it != true }; continue }
            val quiet = if (seen == null) Tuning.NO_REACTION_MS else Tuning.IDLE_GRACE_MS
            withTimeoutOrNull(quiet) { w.busy.first { it != seen }; Unit } ?: return
        }
    }

    /**
     * Phase 12, a steer: the running task was stopped (the caller's Stop); once the brain is idle the steer's task
     * is returned, in the stopped task's mode and scope: its text is [steered] of every part. No text ever goes to
     * a busy brain (it would refuse it). Null, and the bubble says so, when the task did not stop within
     * [Tuning.STEER_WAIT_MS], or there is no task to steer.
     */
    internal suspend fun steer(addition: String): Triple<List<String>, Mode, Boolean>? {
        val g = given ?: return null
        val idle = withTimeoutOrNull(Tuning.STEER_WAIT_MS) {
            stop() // again after the caller's: done once this returns
            val w = lock.withLock { open?.watch } ?: return@withTimeoutOrNull Unit
            w.busy.first { it != true || w.ended } // Paused (or Listening) from the brain; with a finger held, 0.8 to 2.3 s
        }
        if (idle == null) { hooks.error("steer", STEER_LATE); return null }
        return Triple(g.parts + addition, g.mode, g.thisApp)
    }

    /** Phase 12: Forget. The remembered messages go, and the open session's copy in the brain too (rule 14). */
    suspend fun forget() {
        memory.clear()
        lock.withLock { open }?.session?.setMemory("")
    }

    /**
     * Phase 12: upstream's stop phrases ("cancel", "never mind", ...), through android_brain. Asked only about a
     * sentence said to Freefall, idle or working, never for other speech (rule 12); blocking, off the main thread.
     * ponytail: the first call starts Python, so the first sentence said to Freefall waits for that; upgrade: start
     * Python when the listening loop starts.
     */
    internal fun isStop(text: String): Boolean = synchronized(brainLock) { pyBrain().callAttr("is_stop", text).toBoolean() }

    /** The user's Stop: no later command acts. */
    suspend fun stop() { lock.withLock { open }?.session?.stop() }

    /** Ends the session and the process's brain (tests, and the app's own end). */
    suspend fun shutdown() {
        lock.withLock {
            captures?.cancelAndJoin()
            open?.session?.close()
            open = null
            withContext(Dispatchers.IO) {
                synchronized(brainLock) { if (brain != null) { brain = null; pyBrain().callAttr("stop") } }
            }
        }
    }

    /**
     * The one place the brain is started: once per config, with a new token every start, off the
     * main thread. The brain it returns may have been started by an earlier service instance.
     */
    internal suspend fun startedBrain(): Brain = withContext(Dispatchers.IO) {
        synchronized(brainLock) {
            val settings = Settings(this@FreefallService)
            val overrides = withLimits(brainConfig, settings.longestTask)
            val spec = settings.spec()
            // The key's version, never the key: the key is read only to hand it to a brain that starts.
            val cfg = listOf(overrides, spec, Keys.version.get())
            brain?.takeIf { it.config == cfg } ?: run {
                brain = null // forgotten first: a stop or a start that fails leaves no dead port behind
                pyBrain().callAttr("stop") // nothing when none runs; a running one closes its sessions
                val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
                // Only the chosen provider's key goes to the brain. One that cannot be read is no key: the
                // brain then says "No key for <provider>. Paste it in Settings > Models." at the task.
                val env = Settings.keyEnv(settings.provider)
                val keys = org.json.JSONObject()
                (Keys(this@FreefallService).read(env) as? Keys.Read.Key)?.let { keys.put(env, it.text) }
                // Chaquopy puts Python's class name in front ("ValueError: …"): the bubble gets the sentence alone.
                val port = try { pyBrain().callAttr("start", token, overrides, spec, keys.toString()).toInt() }
                    catch (e: PyException) { throw IllegalStateException(e.message?.substringAfter(": ") ?: "The brain did not start.", e) }
                Brain(cfg, port, token).also { brain = it }
            }
        }
    }

    private fun pyBrain(): PyObject {
        // The application's context: Python outlives this service instance.
        if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
        return Python.getInstance().getModule("android_brain")
    }

    /**
     * The capture trigger (Phase 5 runs it while a task is active): calls [capture] at once, again
     * after accessibility events, and at least every [Tuning.HEARTBEAT_MS], never two starts closer
     * than [Tuning.CAPTURE_GAP_MS], until the calling coroutine is cancelled. [capture] says whether it
     * gave a frame; after one that did not, the next comes as soon as the gap allows, at most
     * [Tuning.MISSED_LOOKS] times in a row. One caller at a time:
     * a second concurrent call throws, so two loops can never send frames out of order.
     */
    suspend fun runCaptures(capture: suspend () -> Boolean): Nothing {
        check(capturing.compareAndSet(false, true)) { "the capture trigger already runs" }
        try {
            var last = 0L
            var missed = 0
            while (true) {
                val wait = last + Tuning.CAPTURE_GAP_MS - now()
                if (wait > 0) delay(wait)
                changes.tryReceive() // an event seen before this start is covered by it
                last = now()
                missed = if (capture()) 0 else missed + 1
                if (missed in 1..Tuning.MISSED_LOOKS) continue
                val untilBeat = last + Tuning.HEARTBEAT_MS - now()
                if (untilBeat > 0) withTimeoutOrNull(untilBeat) { changes.receive() }
            }
        } finally {
            capturing.set(false)
        }
    }

    private fun now() = System.nanoTime() / 1_000_000
}

/**
 * Phase 10: what one task did, for the user to read and copy (MainActivity, "Last task"): the app version,
 * mode and scope, the request, every command line with its result, every `say`, how it ended and how long
 * it took. Typed text is masked. Memory only (rule 14): nothing here is written to disk or the log.
 */
class LastTask(private val head: String, private val request: String) {
    private val t0 = android.os.SystemClock.elapsedRealtime()
    private val lines = mutableListOf<String>()
    private var end: String? = null
    private var endAt = 0L

    @Synchronized fun add(line: String) { lines += line }

    /** The first ending counts: a session that closes after a done task does not change how it ended. */
    @Synchronized fun ended(how: String) {
        if (end != null) return
        end = how
        endAt = android.os.SystemClock.elapsedRealtime()
    }

    @Synchronized fun text(): String {
        val secs = ((if (end != null) endAt else android.os.SystemClock.elapsedRealtime()) - t0) / 1000
        val last = end?.let { "Ended: $it, after $secs s" } ?: "Still running, $secs s so far"
        return (listOf(head, "Request: $request") + lines + last).joinToString("\n")
    }

    companion object {
        /** A `type` line without its text: `type "…" (12 chars)`. */
        fun masked(line: String): String = when (val l = runCatching { freefall.core.parseLine(line) }.getOrNull()) {
            is freefall.core.Line.Type -> "type \"…\" (${l.text.length} chars)"
            is freefall.core.Line.TypeElement -> "type #${l.n} \"…\" (${l.text.length} chars)"
            // A type line that does not parse may still hold the text.
            else -> if (line.trimStart().startsWith("type", ignoreCase = true)) "type \"…\"" else line
        }
    }
}
