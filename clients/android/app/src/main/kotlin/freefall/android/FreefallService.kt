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

    /** Screenshots requested from the platform by this instance, display and window ones alike. */
    val screenshots = AtomicInteger()

    /** When the last screenshot of each display or window was requested (ms, monotonic). */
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
        super.onDestroy()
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
