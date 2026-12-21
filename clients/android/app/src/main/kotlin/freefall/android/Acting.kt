package freefall.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.EditorInfo
import freefall.core.AxAction
import freefall.core.AxNode
import freefall.core.DeviceError
import freefall.core.Gesture
import freefall.core.Input
import freefall.core.Key
import freefall.core.Mode
import freefall.core.UserInterrupted
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Acting (Phase 5): the executor. `Hands` carries out what `:core` hands it as a Gesture; element
 * lines (`press #N`, ...) go through `Screen.act`, which calls `act` here. The mode decides the
 * means: Background uses accessibility actions only, Drive adds real touches (`dispatchGesture`).
 *
 * Guards, checked at the moment of acting, never from the last frame:
 * - rule 11: nothing while the screen is off or the keyguard shows;
 * - every point and every sampled point of a stroke inside the visible scope, read with a fresh
 *   window list (`visibleScope`): never on this app's own windows (rule 5), in This app scope
 *   never on another app's (rule 10);
 * - text and keys reach only an editor of another app, in This app scope only the target's.
 * No error text names another app.
 */

/** Rule 11: the screen is on and no keyguard shows. */
fun Context.screenUsable(): Boolean =
    getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked

internal const val SCREEN_OFF = "bad_command: the screen is off or the phone is locked"

private fun awake(c: Context) { if (!c.screenUsable()) throw DeviceError(SCREEN_OFF) }

/** `open "https://…"`: a view intent, http and https only. Built apart so a test can look at it without starting it. */
fun viewIntent(link: String): Intent {
    val uri = Uri.parse(link.trim())
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https" || uri.host.isNullOrEmpty()) throw DeviceError("bad_command: open takes an app name or an http or https link")
    return Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** The visible scope at this moment, from a fresh window list: where the model may touch. */
private fun FreefallService.touchScope(target: Target?): Region {
    val ws = readWindows() ?: throw DeviceError("bad_command: the window list cannot be read")
    val display = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    return visibleScope(ws, display, packageName, target?.pkg, ownRects).region
}

/** The Input of a session: `target` null is Whole phone scope. */
class Hands(private val service: FreefallService, private val target: Target?) : Input {
    override val name = "accessibility"
    private val own = service.packageName

    override suspend fun perform(gesture: Gesture, mode: Mode): String {
        // Rule 11: nothing is dispatched, and a finger held down counts as up (see [letGo]).
        if (!service.screenUsable()) { finger?.let { stale = it }; finger = null; throw DeviceError(SCREEN_OFF) }
        stale?.let { stale = null; goBack(it) }
        if (mode != Mode.Background && mode != Mode.Drive) throw DeviceError("bad_command: ${mode.wire} posts nothing")
        val pointer = gesture is Gesture.Hold || gesture is Gesture.Move || gesture == Gesture.Release
        if (finger != null && !pointer) throw DeviceError("bad_command: a finger is down, release mouse first") // :core refuses first
        if (pointer && mode != Mode.Drive) throw DeviceError("bad_command: hold and release need Drive mode")
        return when (gesture) {
            is Gesture.Hold, is Gesture.Move, Gesture.Release -> held(gesture)
            is Gesture.TypeText -> type(gesture.text)
            is Gesture.PressKey -> key(gesture.key)
            is Gesture.Open -> open(gesture.target)
            else -> if (mode == Mode.Drive) touch(gesture) else node(gesture)
        }
    }

    // ---- Drive: real touches --------------------------------------------------------------------

    private suspend fun touch(g: Gesture): String {
        val scope = service.touchScope(target)
        fun inside(x: Double, y: Double) = scope.contains(x.toInt(), y.toInt())
        fun point(x: Double, y: Double): Path {
            if (!inside(x, y)) throw DeviceError("off_target_window: that point is outside what the model may touch")
            return Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        }
        val strokes = when (g) {
            is Gesture.Tap -> listOf(GestureDescription.StrokeDescription(point(g.x, g.y), 0, Tuning.TAP_MS))
            is Gesture.LongPress -> {
                val ms = ViewConfiguration.getLongPressTimeout() + Tuning.LONG_PRESS_MARGIN_MS
                // ponytail: a touch-and-hold setting longer than GESTURE_MAX_MS minus the margin makes long presses
                // impossible here. If phones need it, allow longer strokes for this one gesture (Stop then waits longer).
                if (ms > Tuning.GESTURE_MAX_MS) throw DeviceError("bad_command: the phone's touch-and-hold delay is too long for a long press")
                listOf(GestureDescription.StrokeDescription(point(g.x, g.y), 0, ms))
            }
            is Gesture.DoubleTap -> point(g.x, g.y).let {
                listOf(
                    GestureDescription.StrokeDescription(it, 0, Tuning.TAP_MS),
                    GestureDescription.StrokeDescription(it, Tuning.TAP_MS + Tuning.DOUBLE_TAP_GAP_MS, Tuning.TAP_MS),
                )
            }
            // ponytail: one plain stroke, the quick swipe. A drag that needs a hold first (drag and drop, moving an
            // icon) is `move`, `hold mouse`, `wait 600`, `move`, `release mouse` since Phase 11; fold that into
            // `drag` only if models keep writing `drag` for it.
            is Gesture.Drag -> {
                if (!along(scope, g.x1, g.y1, g.x2, g.y2)) throw DeviceError("off_target_window: that stroke leaves what the model may touch")
                listOf(GestureDescription.StrokeDescription(line(g.x1, g.y1, g.x2, g.y2), 0, Tuning.DRAG_MS))
            }
            is Gesture.Scroll -> return scroll(scope, g)
            else -> throw DeviceError("bad_command: not a touch")
        }
        return dispatch(strokes)
    }

    /**
     * The scroll (Phase 10). Each stroke is two parts: the finger goes down at the model's point and moves
     * the other way at a steady speed, its share of the amount plus the touch slop the view eats first;
     * then it stays still [Tuning.SWIPE_STILL_MS] and lifts, so nothing flings. When the amount does not
     * fit in the room in front of the point, it is done in several strokes from the same point, one right
     * after another, at most [Tuning.SWIPE_STROKES_MAX]: never does the finger go down away from the point
     * (off the control, or at the screen's edge, where Android's own gestures start). The one exception:
     * with less room in front than the smallest stroke, its start slides back by just what is missing, at
     * most slop + [Tuning.SWIPE_MIN_PX], and the scroll goes on in smallest strokes. A scroll smaller than
     * [Tuning.SWIPE_MIN_PX] is raised to it.
     */
    private suspend fun scroll(first: Region, g: Gesture.Scroll): String {
        val amount = hypot(g.dx.toDouble(), g.dy.toDouble())
        if (amount == 0.0) throw DeviceError("bad_command: scroll by nothing")
        val ux = -g.dx / amount
        val uy = -g.dy / amount
        val slop = ViewConfiguration.get(service).scaledTouchSlop.toDouble()
        val least = slop + Tuning.SWIPE_MIN_PX
        var left = maxOf(amount * Tuning.SWIPE_PER_PX, Tuning.SWIPE_MIN_PX.toDouble()) // travel beyond the slop still to do
        var scope = first
        var made = 0
        // ponytail: strokes count on the view eating the touch slop once per stroke and holding still in
        // between, which a list does; a wheel starts settling to the nearest value between strokes, so a long
        // wheel scroll can end one value off (README, "Device facts"). More than SWIPE_STROKES_MAX strokes'
        // worth moves less than asked. The model sees both in its next screenshot; if that is not enough, wait for
        // a wheel to settle between strokes (its node's value stops changing) and raise SWIPE_STROKES_MAX.
        while (left >= 0.5 && made < Tuning.SWIPE_STROKES_MAX) {
            if (made > 0) {
                currentCoroutineContext().ensureActive() // Stop between strokes: no further stroke
                awake(service) // rule 11 before every stroke
                scope = service.touchScope(target)
            }
            if (!scope.contains(g.x.toInt(), g.y.toInt())) throw DeviceError("off_target_window: that point is outside what the model may touch")
            // How far the line runs inside the scope ahead of the point, sampled as `along` does, up to what is needed.
            val want = slop + maxOf(left, Tuning.SWIPE_MIN_PX.toDouble()) // no stroke is shorter than `least`
            var ahead = 0.0
            while (ahead < want) {
                val n = minOf(ahead + Tuning.PATH_STEP_PX, want)
                if (!scope.contains((g.x + ux * n).toInt(), (g.y + uy * n).toInt())) break
                ahead = n
            }
            val (back, len) = when {
                ahead >= want -> 0.0 to want
                ahead >= least -> {
                    // Equal strokes, so the last one is not tiny: n strokes of left / n each, recomputed per stroke.
                    val net = ahead - slop
                    val n = Math.ceil(left / net)
                    0.0 to slop + (left / n).coerceIn(Tuning.SWIPE_MIN_PX.toDouble(), net)
                }
                else -> (least - ahead) to least
            }
            val x1 = g.x - ux * back; val y1 = g.y - uy * back
            val x2 = x1 + ux * len; val y2 = y1 + uy * len
            if (!along(scope, x1, y1, x2, y2)) throw DeviceError("off_target_window: no room to scroll there inside what the model may touch")
            val ms = (len * Tuning.SWIPE_MS_PER_PX).toLong().coerceIn(Tuning.SWIPE_FAST_MS, Tuning.SWIPE_MS)
            strokeLog?.add(SystemClock.uptimeMillis())
            Finger(service, x1, y1).use {
                to(x2, y2, ms, more = true)
                to(x2, y2, Tuning.SWIPE_STILL_MS, more = false)
            }
            strokeLog?.add(SystemClock.uptimeMillis())
            left -= len - slop
            made++
        }
        return "hid-events"
    }

    /** Sends a held finger's parts; a test can give one that never answers. */
    internal var dispatcher: (GestureDescription, AccessibilityService.GestureResultCallback) -> Boolean =
        { g, cb -> service.dispatchGesture(g, cb, null) }

    /** For the device tests only: when set, each scroll stroke adds its start and end time (uptime ms). */
    internal var strokeLog: MutableList<Long>? = null

    private fun line(x1: Double, y1: Double, x2: Double, y2: Double) =
        Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }

    /** Every point of the segment, sampled every [Tuning.PATH_STEP_PX], is inside the scope. */
    private fun along(scope: Region, x1: Double, y1: Double, x2: Double, y2: Double): Boolean {
        val steps = maxOf(1, (hypot(x2 - x1, y2 - y1) / Tuning.PATH_STEP_PX).toInt())
        return (0..steps).all { i -> scope.contains((x1 + (x2 - x1) * i / steps).toInt(), (y1 + (y2 - y1) * i / steps).toInt()) }
    }

    /**
     * One gesture in one part (taps, long presses, double taps, drags; a scroll is a [Finger]). A stroke once dispatched cannot be called back, so cancelling (Stop, the end of the
     * session) returns at once and dispatches nothing more; a real touch that cancels it is [UserInterrupted].
     */
    private suspend fun dispatch(strokes: List<GestureDescription.StrokeDescription>): String = suspendCancellableCoroutine { c ->
        val g = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
        val sent = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume("hid-events") }
            override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resumeWithException(UserInterrupted()) }
        }, null)
        if (!sent && c.isActive) c.resumeWithException(DeviceError("bad_command: the system refused the gesture"))
    }

    // ---- Drive: a finger held down across lines (Phase 11) ------------------------------------------

    /** The finger `hold mouse` put down, while it is down; [downAt] is where it went down. */
    private var finger: Finger? = null
    private var downAt = 0.0 to 0.0
    /** A finger counted as up while the screen was off, which the system may still hold down: sent back once the screen is usable. */
    private var stale: Finger? = null

    override val held get() = if (finger != null) listOf("mouse_left") else emptyList()

    /**
     * `hold mouse` puts a finger down and leaves it down; `move` moves it in a straight line in [Tuning.DRAG_MS]
     * and leaves it down; `release mouse` keeps it still [Tuning.SWIPE_STILL_MS] and lifts it. One part per line,
     * each checked against the scope as it is now (rule 5, rule 10): a refused line does not move the finger.
     * A part the system cancels (a real touch) is [UserInterrupted], and the finger is up.
     */
    private suspend fun held(g: Gesture): String {
        val f = finger
        try {
            when (g) {
                is Gesture.Hold -> {
                    if (f != null) throw DeviceError("bad_command: a finger is down, release mouse first")
                    val scope = service.touchScope(target)
                    val x = Math.round(g.x).toInt(); val y = Math.round(g.y).toInt()
                    // A still part steps 1 px aside and back (see [Finger]): to a neighbour the guard checked too.
                    val aside = listOf(x + 1 to y, x - 1 to y, x to y + 1, x to y - 1).firstOrNull { scope.contains(it.first, it.second) }
                    if (!scope.contains(x, y) || aside == null) throw DeviceError("off_target_window: that point is outside what the model may touch")
                    val n = Finger(service, x.toDouble(), y.toDouble(), aside.first.toDouble() to aside.second.toDouble(), Long.MAX_VALUE, dispatcher)
                    finger = n // before the part goes out: a Stop while it is on its way lets it go
                    downAt = x.toDouble() to y.toDouble()
                    n.to(n.x, n.y, Tuning.TAP_MS, more = true)
                }
                is Gesture.Move -> {
                    f ?: return "noop" // :core sends a Move only with a finger down
                    if (!along(service.touchScope(target), f.x, f.y, g.x, g.y)) throw DeviceError("off_target_window: that stroke leaves what the model may touch")
                    f.to(g.x, g.y, Tuning.DRAG_MS, more = true)
                }
                else -> {
                    f ?: return "noop"
                    f.to(f.x, f.y, Tuning.SWIPE_STILL_MS, more = false) // from its start the finger counts as up
                }
            }
        } finally {
            if (finger?.down == false) finger = null // refused before it went down, or cancelled by the system
        }
        return "hid-events"
    }

    /**
     * Rule 7: the finger moves back to where it went down, stays still and lifts, so what it dragged goes back.
     * Rule 11: with the screen off or locked nothing is dispatched and the finger counts as up. The system
     * cancels the touch only when the screen stays off a while (measured: 1 s did, a moment did not), so the
     * finger is kept and sent back by the next line or let-go once the screen is usable.
     */
    override suspend fun letGo(): List<String> = withContext(NonCancellable) {
        val f = finger ?: stale ?: return@withContext emptyList()
        val was = finger != null
        finger = null; stale = null
        if (service.screenUsable()) goBack(f) else stale = f
        if (was) listOf("mouse_left") else emptyList()
    }

    /**
     * Back to [downAt] in [Tuning.DRAG_MS], then [Finger.lift]. Never cancelled and bounded: a move back whose
     * answer does not come in time is lifted all the same. A part the system cancels counts as done (the
     * finger is up); a part of a touch the system cancelled earlier completes and reaches no app (measured).
     * ponytail: the move back is not checked against the scope: the touch stays with the window it went down
     * in, and a refusal would leave the finger down, the worst outcome. Check it if a window that comes up
     * over the path is ever seen to take the touch.
     */
    private suspend fun goBack(f: Finger) = withContext(NonCancellable) {
        try {
            withTimeoutOrNull(Tuning.DRAG_MS + Tuning.GESTURE_CALLBACK_MARGIN_MS) {
                if (f.down && (f.x != downAt.first || f.y != downAt.second)) f.to(downAt.first, downAt.second, Tuning.DRAG_MS, more = true)
            }
        } catch (_: Exception) {} // cancelled by the system, or refused: lift() knows what is still down
        f.lift()
    }

    // ---- Background: accessibility actions -------------------------------------------------------

    private suspend fun node(g: Gesture): String {
        val t = target ?: throw DeviceError("no_target_app")
        val (x, y) = when (g) {
            is Gesture.Tap -> g.x to g.y
            is Gesture.LongPress -> g.x to g.y
            is Gesture.DoubleTap -> g.x to g.y
            is Gesture.Scroll -> g.x to g.y
            else -> throw DeviceError("bad_command: that needs Drive mode")
        }
        val scope = service.touchScope(t)
        if (!scope.contains(x.toInt(), y.toInt())) throw DeviceError("off_target_window: that point is outside what the model may touch")
        val takes: (AccessibilityNodeInfo) -> Boolean = when (g) {
            is Gesture.LongPress -> AccessibilityNodeInfo::isLongClickable
            is Gesture.Scroll -> AccessibilityNodeInfo::isScrollable
            else -> AccessibilityNodeInfo::isClickable
        }
        val path = service.pathAt(t, x.toInt(), y.toInt()) ?: throw DeviceError("off_target_element: nothing of the app there")
        // As for `press #N`: only a node the target app itself reports counts (a widget host shows another app's nodes).
        val n = path.lastOrNull { takes(it) && it.packageName?.toString() == t.pkg } ?: throw DeviceError("off_target_element: nothing there takes that action")
        if (!n.isEnabled) throw DeviceError("element_disabled")
        when (g) {
            is Gesture.Tap -> click(n, AccessibilityNodeInfo.ACTION_CLICK)
            is Gesture.LongPress -> click(n, AccessibilityNodeInfo.ACTION_LONG_CLICK)
            is Gesture.DoubleTap -> {
                click(n, AccessibilityNodeInfo.ACTION_CLICK)
                delay(Tuning.DOUBLE_TAP_GAP_MS) // cancellable: Stop between the two clicks posts no second one
                click(n, AccessibilityNodeInfo.ACTION_CLICK)
            }
            is Gesture.Scroll -> {
                // ponytail: an accessibility scroll moves about one page, whatever the amount; only its direction counts.
                // If the model needs finer steps in Background, scroll to a position with ACTION_SCROLL_IN_DIRECTION or
                // setProgress where the node offers it.
                val down = abs(g.dy) >= abs(g.dx)
                val (exact, fallback) = when {
                    down && g.dy > 0 -> AccessibilityAction.ACTION_SCROLL_DOWN to AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    down -> AccessibilityAction.ACTION_SCROLL_UP to AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    g.dx > 0 -> AccessibilityAction.ACTION_SCROLL_RIGHT to AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else -> AccessibilityAction.ACTION_SCROLL_LEFT to AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                click(n, if (n.actionList.any { it.id == exact.id }) exact.id else fallback)
            }
        }
        return "ax-press"
    }

    // ---- keys and text ---------------------------------------------------------------------------

    /** May text and keys go to an editor of `pkg`? Never this app's own (rule 5); in This app scope only the target's (rule 10). */
    private fun receives(pkg: String?) = pkg != null && pkg != own && (target == null || pkg == target.pkg)

    private suspend fun type(text: String): String {
        editor { ic, _ -> ic.commitText(text, 1, null) }?.let { return "ax-insert" }
        // No input connection: set the text of the focused field. Its text is never read (rule 4).
        // ponytail: this replaces what the field held. Insert at the cursor instead if models type into fields with text.
        val n = service.focusedField() ?: throw DeviceError("no_target_app: no text field has the focus")
        if (!receives(n.packageName?.toString())) throw DeviceError("off_target_window: the field in focus is not one the model may type into")
        if (!n.isEnabled) throw DeviceError("element_disabled")
        setText(n, text)
        return "ax-value"
    }

    private suspend fun key(k: Key): String = when (k) {
        Key.Back -> {
            val focused = service.focusedWindowPackage()
            if (!receives(focused)) throw DeviceError("off_target_window: the window in front is not one the model may press back in")
            global(AccessibilityService.GLOBAL_ACTION_BACK)
        }
        Key.Home -> {
            if (target != null) throw DeviceError("off_target_app: home leaves the app this task is limited to")
            global(AccessibilityService.GLOBAL_ACTION_HOME)
        }
        Key.Return -> editor { ic, info ->
            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                ic.performEditorAction(action)
                "ax-confirm"
            } else {
                keyPress(ic, KeyEvent.KEYCODE_ENTER)
                "pid-events"
            }
        } ?: throw DeviceError("no_target_app: no text field has the focus")
        Key.Delete -> editor { ic, _ -> keyPress(ic, KeyEvent.KEYCODE_DEL); "pid-events" }
            ?: throw DeviceError("no_target_app: no text field has the focus")
    }

    private fun keyPress(ic: InputMethod.AccessibilityInputConnection, code: Int) {
        val t = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    private fun global(action: Int): String {
        if (!service.performGlobalAction(action)) throw DeviceError("bad_command: the system refused the key")
        return "pid-events"
    }

    /**
     * Runs `use` with the input connection of the editor in focus, on the main thread, where the
     * service's input state is written. Waits up to [Tuning.FOCUS_WAIT_MS] for a field to take the focus
     * (the model often taps a field and types in the same turn). Null when no editor has it by then.
     * The editor's text is never read (rule 4): no getSurroundingText.
     */
    private suspend fun <T : Any> editor(use: (InputMethod.AccessibilityInputConnection, EditorInfo) -> T): T? {
        val end = SystemClock.uptimeMillis() + Tuning.FOCUS_WAIT_MS
        while (true) {
            val done = withContext(Dispatchers.Main) {
                val im = service.inputMethod ?: return@withContext null
                val ic = im.currentInputConnection
                val info = im.currentInputEditorInfo
                if (!im.currentInputStarted || ic == null || info == null) return@withContext null
                if (!receives(info.packageName)) throw DeviceError("off_target_window: the field in focus is not one the model may type into")
                use(ic, info)
            }
            if (done != null) return done
            if (SystemClock.uptimeMillis() >= end) return null
            delay(Tuning.FOCUS_POLL_MS)
        }
    }

    // ---- open --------------------------------------------------------------------------------------

    private suspend fun open(name: String): String {
        if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(name.trim())) {
            if (target != null) throw DeviceError("off_target_app: this task is limited to one app")
            val intent = viewIntent(name)
            try { service.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { throw DeviceError("bad_command: nothing on the phone opens that link") }
            return "workspace"
        }
        val pm = service.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // This app's own activities are never started: its label counts as not found.
        val hit = (if (target != null) {
            // This app: the target is known by its package, so the name only has to be the session's target
            // name (`:core` checks the same), whatever its launcher entry is called.
            if (!name.trim().equals(target.label.trim(), ignoreCase = true)) throw DeviceError("off_target_app: this task is limited to one app")
            pm.queryIntentActivities(Intent(launcher).setPackage(target.pkg), 0).firstOrNull { it.activityInfo.packageName != own }
        } else {
            // ponytail: the first launcher entry with that label wins. Ask the user when two apps share a name.
            pm.queryIntentActivities(launcher, 0).firstOrNull {
                it.activityInfo.packageName != own && it.loadLabel(pm).toString().trim().equals(name.trim(), ignoreCase = true)
            }
        }) ?: throw DeviceError("open_not_found")
        val pkg = hit.activityInfo.packageName
        // The launcher's own intent (no package set): a task the launcher started comes to the front as it is.
        service.startActivity(
            Intent(launcher).setClassName(pkg, hit.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        )
        // An app that starts slowly is no error (an error here would end the task): wait a little, then answer.
        val end = SystemClock.uptimeMillis() + Tuning.OPEN_WAIT_MS
        while (SystemClock.uptimeMillis() < end && service.readWindows()?.any { it.pkg == pkg } != true) delay(Tuning.FOCUS_POLL_MS)
        return "workspace"
    }
}

// ---- a gesture in parts (Phase 10) ---------------------------------------------------------------------

private const val REFUSED = "bad_command: the system refused the gesture"

/**
 * One finger, sent in parts: one dispatchGesture per part, each part continuing the one before
 * (`continueStroke`) and sent only when that one completed, so the pointer stays down in between and
 * the app sees one unbroken touch. All parts together stay within [Tuning.GESTURE_MAX_MS].
 *
 * A part the system cancels (a real touch, the screen going off) ends the whole gesture as
 * [UserInterrupted]: the system has lifted the finger itself. Otherwise, once the first part went out,
 * [lift] always goes out too, also when the caller is cancelled (Stop): no finger is ever left down.
 * Phase 11 keeps a Finger down across commands: it calls [to] with `more = true` and [lift] later.
 *
 * Points are whole pixels (the system rounds them anyway, and a part must start exactly where the last
 * one ended). A still part goes 1 px back along the way the finger came and returns, not nowhere:
 * measured on API 36, a part that does not move sends no events and ends at once (so the lift came
 * right after the move, and lists flung), and a part continuing such a part is cancelled. That pixel
 * lies on the path the caller's guard already checked.
 *
 * Stop waits for [lift], so the lift's waits for the system are bounded (rule 7): for the part on its way
 * no longer than that part's own time and [Tuning.GESTURE_CALLBACK_MARGIN_MS], then for the lift's own
 * answer as long at most. A part whose answer has not come by then is not taken as lifted: the answer can
 * be late with the finger still down, so the lift goes out all the same. It continues that part, so the
 * system plays it after the part, or cancels the touch when it cannot; either way the finger comes up.
 * A part not cancelled waits for its answer as long as it takes, which Stop can end: the answer comes on
 * the main thread, which was once seen busy 4.4 s while an app started, and a late answer is not a failure.
 * `dispatch` sends the gesture; a test can give one that never answers.
 */
internal class Finger(
    private val service: AccessibilityService,
    x: Double,
    y: Double,
    /** Phase 11: a checked neighbouring pixel, so the first part may stay still (`hold mouse`). */
    private var back: Pair<Double, Double>? = null, // the pixel 1 px back along the last part that moved
    /** All parts together at most this long; a finger held across lines has no total, one part per line. */
    private val maxMs: Long = Tuning.GESTURE_MAX_MS,
    private val dispatch: (GestureDescription, AccessibilityService.GestureResultCallback) -> Boolean =
        { g, cb -> service.dispatchGesture(g, cb, null) },
) {
    var x = Math.round(x).toDouble(); private set
    var y = Math.round(y).toDouble(); private set
    /** The finger is down after the last part (or will be, while that part is on its way). */
    val down get() = stroke != null
    private var stroke: GestureDescription.StrokeDescription? = null // the last part out, when the finger stays down after it
    private var flight: CompletableDeferred<Boolean>? = null // the last part's end: true completed, false cancelled by the system
    private var flightBy = 0L // uptime by which that end is taken as come
    private var used = 0L

    /**
     * The next part: from where the finger is to (toX, toY) in `ms`, a still part (see [Finger]) when
     * that is the same point. The first part puts the finger down. `more`: it stays down after this part.
     */
    suspend fun to(toX: Double, toY: Double, ms: Long, more: Boolean) {
        check(used == 0L || stroke != null) { "this finger has lifted" }
        if (used + ms > maxMs) throw DeviceError("bad_command: the gesture is too long")
        if (used > 0) awake(service) // rule 11 between parts too: the caller's `use` lifts, nothing more is touched
        val x2 = Math.round(toX).toDouble(); val y2 = Math.round(toY).toDouble()
        val path = line(x2, y2)
        val prev = stroke
        val was = Triple(x, y, back)
        val s = prev?.continueStroke(path, 0, ms, more) ?: GestureDescription.StrokeDescription(path, 0, ms, more)
        used += ms
        stroke = s.takeIf { more }
        if (x2 != x || y2 != y) {
            val d = hypot(x - x2, y - y2)
            back = Math.round(x2 + (x - x2) / d).toDouble() to Math.round(y2 + (y - y2) / d).toDouble()
        }
        x = x2; y = y2
        try {
            send(s, ms)
        } catch (e: DeviceError) {
            if (e.error == REFUSED) { stroke = prev; x = was.first; y = was.second; back = was.third } // the finger is as it was
            throw e
        }
    }

    /** Lifts a finger that is down: a still last part where it is, after the part still on its way. Never cancelled, never without end. */
    suspend fun lift() = withContext(NonCancellable) {
        // The part on its way first, but not past its own time and the margin.
        flight?.let { f ->
            val ended = withTimeoutOrNull((flightBy - SystemClock.uptimeMillis()).coerceAtLeast(0)) { f.await() }
            if (ended == false) stroke = null // cancelled by the system: the finger is up
            // No answer in time: the finger may still be down (a late answer), so the lift goes out all the same.
        }
        val s = stroke ?: return@withContext
        stroke = null
        try { send(s.continueStroke(line(x, y), 0, Tuning.SWIPE_STILL_MS, false), Tuning.SWIPE_STILL_MS, bounded = true) } catch (_: Exception) {}
    }

    /** From where the finger is to (x2, y2); a still path, 1 px back and again, when that is the same pixel. */
    private fun line(x2: Double, y2: Double) = Path().apply {
        moveTo(x.toFloat(), y.toFloat())
        if (x2 != x || y2 != y) {
            lineTo(x2.toFloat(), y2.toFloat())
        } else {
            // A first part stays still only with a neighbouring pixel the guard has checked (`hold mouse`).
            val (bx, by) = back ?: throw IllegalStateException("a finger's first part cannot stay still: it has no checked way back")
            lineTo(bx.toFloat(), by.toFloat()); lineTo(x.toFloat(), y.toFloat())
        }
    }

    /** Runs `parts`, then lifts whatever is still down. "hid-events" when they all went through. */
    suspend fun use(parts: suspend Finger.() -> Unit): String {
        try { parts() } finally { lift() }
        return "hid-events"
    }

    private suspend fun send(s: GestureDescription.StrokeDescription, ms: Long, bounded: Boolean = false) {
        val done = CompletableDeferred<Boolean>()
        flight = done
        flightBy = SystemClock.uptimeMillis() + ms + Tuning.GESTURE_CALLBACK_MARGIN_MS
        val sent = dispatch(GestureDescription.Builder().addStroke(s).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        })
        if (!sent) { flight = null; throw DeviceError(REFUSED) }
        when (if (bounded) withTimeoutOrNull(ms + Tuning.GESTURE_CALLBACK_MARGIN_MS) { done.await() } else done.await()) {
            true -> {}
            false -> { stroke = null; throw UserInterrupted() }
            null -> { flight = null; stroke = null } // the lift's own answer did not come in time: nothing more can be done
        }
    }
}

// ---- element lines (Screen.act) -------------------------------------------------------------------

/**
 * `press #N`, `focus #N`, `type #N "…"` on a node of the last tree, after `:core`'s re-check. Press
 * clicks the node, or its nearest clickable ancestor in the same window; Focus gives it input focus;
 * Insert sets its text. Never a touch at the element's centre.
 */
internal fun FreefallService.act(target: Target?, node: AxNode, action: AxAction, text: String?): String {
    awake(this)
    val t = target ?: throw DeviceError("no_target_app")
    val n = node.handle as? AccessibilityNodeInfo ?: throw DeviceError("bad_command: not a node of this phone")
    if (!n.refresh()) throw DeviceError("stale_target")
    if (n.packageName?.toString() != t.pkg) throw DeviceError("off_target_window: that element is not in the app this task is limited to")
    return when (action) {
        AxAction.Press -> {
            val p = if (n.isClickable) n else pathTo(n)?.dropLast(1)?.lastOrNull { it.isClickable && it.packageName?.toString() == t.pkg }
                ?: throw DeviceError("off_target_element: that element cannot be pressed")
            if (!p.isEnabled) throw DeviceError("element_disabled")
            click(p, AccessibilityNodeInfo.ACTION_CLICK)
            "ax-press"
        }
        AxAction.Focus -> { click(n, AccessibilityNodeInfo.ACTION_FOCUS); "ax-focus" }
        AxAction.Insert -> {
            if (!n.isEditable) throw DeviceError("bad_command: that element takes no text")
            if (!n.isEnabled) throw DeviceError("element_disabled")
            setText(n, text.orEmpty())
            "ax-value"
        }
    }
}

// ---- nodes ------------------------------------------------------------------------------------------

/** With UNINTERRUPTIBLE the app answers with the node and its batch at once (README, "Nodes"). */
private const val FETCH = AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID or AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

private fun click(n: AccessibilityNodeInfo, action: Int) {
    if (!n.performAction(action)) throw DeviceError("bad_command: the app refused the action")
}

private fun setText(n: AccessibilityNodeInfo, text: String) {
    val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
    if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw DeviceError("bad_command: the app refused the text")
}

/** Walks one window's tree from `root`, depth first, at most [Tuning.TREE_NODE_LIMIT] nodes. */
private class Walk(val root: AccessibilityNodeInfo) {
    private var count = 0
    fun kids(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        if (++count > Tuning.TREE_NODE_LIMIT) throw DeviceError("bad_command: the app's screen is too large to read")
        return (0 until n.childCount).mapNotNull { n.getChild(it, FETCH) }
    }
}

/**
 * The deepest visible node of the target's top window at (x, y), with its ancestors: root first. The
 * child drawn last is on top, so children are searched last first. Null when no window of the target is there.
 * ponytail: the order of the children stands in for the drawing order. Sort by
 * AccessibilityNodeInfo.getDrawingOrder if a click lands on a view that another one covers.
 */
private fun FreefallService.pathAt(t: Target, x: Int, y: Int): List<AccessibilityNodeInfo>? {
    val w = readWindows()?.firstOrNull { it.pkg == t.pkg && it.bounds.contains(x, y) } ?: return null
    val walk = Walk(w.root ?: return null)
    fun down(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
        if (!n.isVisibleToUser || !Rect().also(n::getBoundsInScreen).contains(x, y)) return null
        for (c in walk.kids(n).asReversed()) down(c)?.let { return listOf(n) + it }
        return listOf(n)
    }
    return down(walk.root)
}

/** `n` and its ancestors, root first, read fresh from its window (never getParent: README, "Nodes"). */
private fun FreefallService.pathTo(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
    val w = readWindows()?.firstOrNull { it.id == n.windowId } ?: return null
    val walk = Walk(w.root ?: return null)
    fun find(c: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
        if (c == n) return listOf(c)
        for (k in walk.kids(c)) find(k)?.let { return listOf(c) + it }
        return null
    }
    return find(walk.root)
}

/** The editable node with input focus, in any window. */
private fun FreefallService.focusedField(): AccessibilityNodeInfo? {
    for (w in readWindows().orEmpty()) {
        val walk = Walk(w.root ?: continue)
        fun find(c: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (c.isFocused && c.isEditable) return c
            for (k in walk.kids(c)) find(k)?.let { return it }
            return null
        }
        find(walk.root)?.let { return it }
    }
    return null
}

/** The package of the window with input focus, read fresh; null when there is none or it cannot be read. */
private fun FreefallService.focusedWindowPackage(): String? {
    clearCache()
    val w = try { windows } catch (_: RuntimeException) { return null }
    return w.firstOrNull { it.isFocused }?.root?.packageName?.toString()
}
