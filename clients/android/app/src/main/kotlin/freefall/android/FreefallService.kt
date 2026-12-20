package freefall.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import freefall.core.ConsentStore
import freefall.core.Hooks
import freefall.core.LoopbackTransport
import freefall.core.Mode
import freefall.core.Session
import freefall.core.SessionConfig
import freefall.core.TaskUpdated
import android.view.WindowManager
import java.security.SecureRandom
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 */
class FreefallService : AccessibilityService() {
    companion object {
        private val current = MutableStateFlow<FreefallService?>(null)
        val connected: StateFlow<FreefallService?> = current
    }

    /** Screenshots requested from the platform by this instance: one per window and try. */
    val screenshots = AtomicInteger()

    /** When the last screenshot of each window was requested (ms, monotonic). */
    internal val lastScreenshotAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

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
        current.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only a nudge for the trigger; the event's own content is never read or kept.
        changes.trySend(Unit)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        current.compareAndSet(this, null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        current.compareAndSet(this, null)
        scope.cancel()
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

    /** The brain's config overrides, a JSON object (Phase 7). A change restarts the brain at the next task. */
    @Volatile var brainConfig: String = "{}"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private var brain: Pair<String, Int>? = null // config, port
    private var token = ""
    private var open: Open? = null
    private var captures: Job? = null

    private class Open(val key: List<Any?>, val session: Session, val watch: Watch)

    /** Busy or idle, from the brain's labels and task updates; null until it reacts to the latest text. */
    private inner class Watch : Hooks {
        val busy = MutableStateFlow<Boolean?>(null)
        @Volatile var ended = false
        override fun label(label: String, detail: String?) {
            hooks.label(label, detail)
            when (label) {
                "Thinking", "Working" -> busy.value = true
                // An idle label from before the text (it can come around it) is not the end.
                "Listening", "Paused" -> if (busy.value == true) busy.value = false
            }
        }
        override fun task(update: TaskUpdated) {
            hooks.task(update)
            when (update.state) {
                "active", "queued" -> busy.value = true
            }
        }
        override fun say(text: String) = hooks.say(text)
        override fun error(code: String, message: String) = hooks.error(code, message)
        override fun ink(mark: freefall.core.Ink) = hooks.ink(mark)
        override suspend fun confirm(summary: String, countdownS: Double) = hooks.confirm(summary, countdownS)
        override suspend fun consent(all: List<String>, new: List<String>) = hooks.consent(all, new)
        override fun closed(reason: String) {
            ended = true
            busy.value = false
            scope.launch { lock.withLock { if (open?.watch === this@Watch) open = null } }
            hooks.closed(reason)
        }
    }

    /**
     * Gives the brain a task. A new session when mode, scope, target or brain changed, else the open
     * one. This app scope (`thisApp`) binds the app in front now. Throws SessionRefused when the
     * brain is not ours or consent is no; IllegalStateException when This app finds no app in front.
     */
    suspend fun task(text: String, mode: Mode = Mode.DryRun, thisApp: Boolean = false, driveConsent: Boolean = false): Unit = lock.withLock {
        val target = if (thisApp) frontTarget() ?: throw IllegalStateException("no app in front to limit the task to") else null
        val port = brainPort()
        val key = listOf(mode, target, driveConsent, port)
        var o = open?.takeIf { it.key == key && !it.watch.ended }
        if (o == null) {
            open?.session?.close()
            open = null
            val display = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val watch = Watch()
            val screen = Screen(this, target)
            val session = Session(
                SessionConfig(token, display.width(), display.height(), mode, target?.label, driveConsent),
                LoopbackTransport(port), screen, screen, Hands(this, target), watch, consentStore, scope,
            )
            try { session.start() } catch (e: Exception) { session.close(); throw e }
            o = Open(key, session, watch)
            open = o
        }
        o.watch.busy.value = null
        val first = CompletableDeferred<Unit>()
        if (captures?.isActive != true) captures = scope.launch {
            val loop = launch { runCaptures { if (o.session.captureOnce()) first.complete(Unit) } }
            untilIdle(o.watch)
            loop.cancel()
        } else first.complete(Unit)
        if (!o.session.stopped) withTimeoutOrNull(Tuning.FIRST_FRAME_WAIT_MS) { first.await() }
        o.session.sendText(text)
    }

    /** Frames run until the brain is idle again for a moment, or it never reacts, or the session ends. */
    private suspend fun untilIdle(w: Watch) {
        withTimeoutOrNull(Tuning.NO_REACTION_MS) { w.busy.first { it != null } } ?: return
        while (!w.ended) {
            w.busy.first { it == false }
            if (w.ended || withTimeoutOrNull(Tuning.IDLE_GRACE_MS) { w.busy.first { it == true } } == null) return
        }
    }

    /** The user's Stop: no later command acts. */
    suspend fun stop() { lock.withLock { open }?.session?.stop() }

    /** Ends the session and the brain (tests, and the app's own end). */
    suspend fun shutdown() = lock.withLock {
        captures?.cancel()
        open?.session?.close()
        open = null
        brain?.let { withContext(Dispatchers.IO) { pyBrain().callAttr("stop") } }
        brain = null
    }

    /** The one place the brain is started: once per config, with a new token every start, off the main thread. */
    private suspend fun brainPort(): Int = withContext(Dispatchers.IO) {
        val cfg = brainConfig
        brain?.takeIf { it.first == cfg }?.let { return@withContext it.second }
        open?.session?.close()
        open = null
        if (brain != null) pyBrain().callAttr("stop")
        brain = null
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        token = bytes.joinToString("") { "%02x".format(it) }
        val port = pyBrain().callAttr("start", token, cfg).toInt()
        brain = cfg to port
        port
    }

    private fun pyBrain(): PyObject {
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        return Python.getInstance().getModule("android_brain")
    }

    /**
     * The capture trigger (Phase 5 runs it while a task is active): calls [capture] at once, again
     * after accessibility events, and at least every [Tuning.HEARTBEAT_MS], never two starts closer
     * than [Tuning.CAPTURE_GAP_MS], until the calling coroutine is cancelled. One caller at a time:
     * a second concurrent call throws, so two loops can never send frames out of order.
     */
    suspend fun runCaptures(capture: suspend () -> Unit): Nothing {
        check(capturing.compareAndSet(false, true)) { "the capture trigger already runs" }
        try {
            var last = 0L
            while (true) {
                val wait = last + Tuning.CAPTURE_GAP_MS - now()
                if (wait > 0) delay(wait)
                changes.tryReceive() // an event seen before this start is covered by it
                last = now()
                capture()
                val untilBeat = last + Tuning.HEARTBEAT_MS - now()
                if (untilBeat > 0) withTimeoutOrNull(untilBeat) { changes.receive() }
            }
        } finally {
            capturing.set(false)
        }
    }

    private fun now() = System.nanoTime() / 1_000_000
}
