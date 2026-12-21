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
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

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
        awake(service)
        if (mode != Mode.Background && mode != Mode.Drive) throw DeviceError("bad_command: ${mode.wire} posts nothing")
        return when (gesture) {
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
            // ponytail: one plain stroke, so a drag that needs a hold first (drag and drop, moving an icon) does not
            // work. Add a hold at the start, as a still first part of a [Finger], if the model needs it.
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
     * The scroll (Phase 10), in two parts: the finger goes down at the point and moves the other way,
     * the amount plus the touch slop the view eats first, at a steady speed; then it stays still
     * [Tuning.SWIPE_STILL_MS] and lifts, so nothing flings. A stroke that would leave the scope slides
     * back along its own line just far enough to fit; it is shorter only when the line has less room.
     */
    private suspend fun scroll(scope: Region, g: Gesture.Scroll): String {
        val amount = hypot(g.dx.toDouble(), g.dy.toDouble())
        if (amount == 0.0) throw DeviceError("bad_command: scroll by nothing")
        if (!scope.contains(g.x.toInt(), g.y.toInt())) throw DeviceError("off_target_window: that point is outside what the model may touch")
        val ux = -g.dx / amount
        val uy = -g.dy / amount
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        val want = amount * Tuning.SWIPE_PER_PX + slop
        // How far the line runs inside the scope from the point, ahead (1) or back (-1), sampled as `along` does.
        fun room(way: Int): Double {
            var d = 0.0
            while (d < want) {
                val n = minOf(d + Tuning.PATH_STEP_PX, want)
                if (!scope.contains((g.x + way * ux * n).toInt(), (g.y + way * uy * n).toInt())) break
                d = n
            }
            return d
        }
        val ahead = room(1)
        val len = minOf(want, ahead + room(-1))
        if (len < slop + Tuning.SWIPE_MIN_PX) throw DeviceError("off_target_window: no room to scroll there inside what the model may touch")
        val back = (len - ahead).coerceAtLeast(0.0)
        val x1 = g.x - ux * back; val y1 = g.y - uy * back
        val x2 = x1 + ux * len; val y2 = y1 + uy * len
        if (!along(scope, x1, y1, x2, y2)) throw DeviceError("off_target_window: no room to scroll there inside what the model may touch")
        return Finger(service, x1, y1).use {
            to(x2, y2, Tuning.SWIPE_MS, more = true)
            to(x2, y2, Tuning.SWIPE_STILL_MS, more = false)
        }
    }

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
 * one ended). A still part goes 1 px aside and back, not nowhere: measured on API 36, a part that does
 * not move sends no events and ends at once (so the lift came right after the move, and lists flung),
 * and a part continuing such a part is cancelled.
 */
internal class Finger(private val service: AccessibilityService, x: Double, y: Double) {
    private var x = Math.round(x).toDouble()
    private var y = Math.round(y).toDouble()
    private var stroke: GestureDescription.StrokeDescription? = null // the last part out, when the finger stays down after it
    private var flight: CompletableDeferred<Boolean>? = null // the last part's end: true completed, false cancelled by the system
    private var used = 0L

    /**
     * The next part: from where the finger is to (toX, toY) in `ms`, a still part (see [Finger]) when
     * that is the same point. The first part puts the finger down. `more`: it stays down after this part.
     */
    suspend fun to(toX: Double, toY: Double, ms: Long, more: Boolean) {
        check(used == 0L || stroke != null) { "this finger has lifted" }
        if (used + ms > Tuning.GESTURE_MAX_MS) throw DeviceError("bad_command: the gesture is too long")
        if (used > 0) awake(service) // rule 11 between parts too: the caller's `use` lifts, nothing more is touched
        val x2 = Math.round(toX).toDouble(); val y2 = Math.round(toY).toDouble()
        val path = line(x2, y2)
        val prev = stroke
        val was = x to y
        val s = prev?.continueStroke(path, 0, ms, more) ?: GestureDescription.StrokeDescription(path, 0, ms, more)
        used += ms
        stroke = s.takeIf { more }
        x = x2; y = y2
        try {
            send(s)
        } catch (e: DeviceError) {
            stroke = prev; x = was.first; y = was.second // refused: the finger is as it was
            throw e
        }
    }

    /** Lifts a finger that is down: a still last part where it is, after the part still on its way. Never cancelled. */
    suspend fun lift() = withContext(NonCancellable) {
        // A new gesture would cancel the part on its way, so wait for it (at most GESTURE_MAX_MS).
        if (flight?.await() == false) stroke = null // the system cancelled it: the finger is up
        val s = stroke ?: return@withContext
        stroke = null
        try { send(s.continueStroke(line(x, y), 0, Tuning.SWIPE_STILL_MS, false)) } catch (_: Exception) {}
    }

    /** From where the finger is to (x2, y2); a still path when that is the same pixel. */
    private fun line(x2: Double, y2: Double) = Path().apply {
        moveTo(x.toFloat(), y.toFloat())
        if (x2 != x || y2 != y) lineTo(x2.toFloat(), y2.toFloat()) else { lineTo(x.toFloat() + 1, y.toFloat()); lineTo(x.toFloat(), y.toFloat()) }
    }

    /** Runs `parts`, then lifts whatever is still down. "hid-events" when they all went through. */
    suspend fun use(parts: suspend Finger.() -> Unit): String {
        try { parts() } finally { lift() }
        return "hid-events"
    }

    private suspend fun send(s: GestureDescription.StrokeDescription) {
        val done = CompletableDeferred<Boolean>()
        flight = done
        val sent = service.dispatchGesture(GestureDescription.Builder().addStroke(s).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        }, null)
        if (!sent) { flight = null; throw DeviceError("bad_command: the system refused the gesture") }
        if (!done.await()) { stroke = null; throw UserInterrupted() }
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
