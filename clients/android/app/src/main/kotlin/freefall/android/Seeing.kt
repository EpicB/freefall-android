package freefall.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import freefall.core.Accessibility
import freefall.core.AxAction
import freefall.core.AxNode
import freefall.core.Capture
import freefall.core.DeviceError
import freefall.core.Frame
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Seeing (Phase 4): which part of the screen the model may see (visibleScope), frames (Screen.grab),
 * the target's element tree (Screen.tree) and the target itself (frontTarget).
 *
 * Every window of this app's own package is outside the scope, activities and overlays alike:
 * black in frames, never walked, never the target. The model sees and operates other apps only.
 *
 * A frame is put together from one picture per window, in both scopes, and never from a picture of
 * the display. Where a window is, and where its password fields are, comes from its tree, and the
 * system places both with a copy of the window positions that it renews only when the screen has
 * been still for a moment: up to half a second late while a window opens, closes or moves
 * (measured: README, "Device facts"). A picture of the display is not late, so in one a password
 * field can be far from its mask. A window's picture is laid down with the same late position as
 * its masks, so the two cannot come apart.
 */

/** The app in front when the task is given, This app scope. Compared by package, sent by label. */
data class Target(val pkg: String, val label: String)

/** One window as the scope sees it, from `getWindows()`. `pkg` is null when its root cannot be read. */
class Win(
    val id: Int,
    val type: Int,
    val layer: Int,
    val pkg: String?,
    val bounds: Rect,
    /** Where it takes touches (`getRegionInScreen`). */
    val touchable: Region,
    val root: AccessibilityNodeInfo? = null,
    /** For messages: a window whose root cannot be read has no package to name it by. */
    val title: String? = null,
)

/** The visible scope, and the windows to draw into a frame, lowest first, each with its clip. */
class Scope(val region: Region, val draws: List<Pair<Win, Region>>)

/**
 * The one function that decides what the model may see (frames) and touch (Phase 5's guard).
 *
 * Whole phone (`target` null): the display minus every window of this app (`own`) and the `extra`
 * rectangles; every other window is drawn, one over the other, each cut to that. This app: the parts
 * of the target's windows that no window above covers (another app's by its touchable region, this
 * app's by its bounds and touchable region), minus `extra`; only the target's windows are drawn.
 * A window whose package is unknown is another app's. `windows` are in any order.
 */
fun visibleScope(windows: List<Win>, display: Rect, own: String, target: String?, extra: List<Rect>): Scope {
    val cut = Region().apply { extra.forEach { op(it, Region.Op.UNION) } }
    if (target == null) {
        val r = Region(display)
        windows.filter { it.pkg == own }.forEach { r.op(ownArea(it), Region.Op.DIFFERENCE) }
        r.op(cut, Region.Op.DIFFERENCE)
        return Scope(r, windows.filter { it.pkg != own }.sortedBy { it.layer }.map { it to r })
    }
    val covered = Region(cut)
    val draws = mutableListOf<Pair<Win, Region>>()
    for (w in windows.sortedByDescending { it.layer }) {
        when (w.pkg) {
            own -> covered.op(ownArea(w), Region.Op.UNION)
            target -> {
                val clip = Region(w.bounds).apply { op(display, Region.Op.INTERSECT); op(covered, Region.Op.DIFFERENCE) }
                if (!clip.isEmpty) draws += w to clip
            }
            else -> covered.op(w.touchable, Region.Op.UNION)
        }
    }
    val region = Region().apply { draws.forEach { op(it.second, Region.Op.UNION) } }
    return Scope(region, draws.reversed())
}

private fun ownArea(w: Win) = Region(w.touchable).apply { op(w.bounds, Region.Op.UNION) }

/**
 * Whole phone: each window with its part that no window above covers (by the same areas as [visibleScope]) and
 * no `extra` rectangle: where its controls can be seen and touched. The list of controls has only those.
 */
fun uncovered(windows: List<Win>, display: Rect, own: String, extra: List<Rect>): List<Pair<Win, Region>> {
    val covered = Region().apply { extra.forEach { op(it, Region.Op.UNION) } }
    return windows.sortedByDescending { it.layer }.map { w ->
        val part = Region(w.bounds).apply { op(display, Region.Op.INTERSECT); op(covered, Region.Op.DIFFERENCE) }
        covered.op(if (w.pkg == own) ownArea(w) else w.touchable, Region.Op.UNION)
        w to part
    }
}

/** The tree as `part` of the screen shows it: a node whose centre is elsewhere is not listed; its children still can be. */
private fun AxNode.shownIn(part: Region): AxNode {
    val (x, y, w, h) = rect
    return copy(role = if (part.contains(x + w / 2, y + h / 2)) role else "", children = children.map { it.shownIn(part) })
}

/**
 * The screen's windows, top first; null when the list cannot be read.
 *
 * Every read starts with an empty node cache. The platform keeps the nodes it has handed out and
 * repairs them from events that come 100 ms and more after the screen changed (README, "Device
 * facts"): a tree walked from that cache can show a password field where it no longer is.
 */
fun AccessibilityService.readWindows(): List<Win>? {
    clearCache()
    val ws = try { windows } catch (_: RuntimeException) { return null }
    if (ws.isEmpty()) return null
    return ws.map { w -> win(w) }.sortedByDescending { it.layer }
}

private fun win(w: AccessibilityWindowInfo): Win {
    val root = w.root
    val bounds = Rect().also(w::getBoundsInScreen)
    val touchable = Region().also(w::getRegionInScreen)
    return Win(w.id, w.type, w.layer, root?.packageName?.toString(), bounds, touchable, root, w.title?.toString())
}

/** What one window list looked like, to tell whether it changed during a capture. */
private fun shape(ws: List<Win>) = ws.map { Triple(it.id, it.pkg, it.bounds) }

/**
 * The target: the top application window that is not this app's own, its package and label.
 * Null when there is none, or when the top one's owner cannot be read.
 */
fun FreefallService.frontTarget(): Target? {
    val ws = readWindows() ?: return null
    for (w in ws) {
        if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
        val pkg = w.pkg ?: return null
        if (pkg == packageName) continue
        val label = try {
            packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
        } catch (_: Exception) {
            pkg
        }
        return Target(pkg, label)
    }
    return null
}

// ---- trees -----------------------------------------------------------------------------------

/** The tree could not be read completely: no frame, no table (rule 4). */
class TreeUnreadable(why: String) : Exception(why)

/**
 * One window's tree as [AxNode]s, rects in screen pixels. `passwords` gets the bounds of every
 * password field. Not-important views are walked (a hidden password field is still found) but
 * get no role, so the table lists what TalkBack would list. A password field's text is never read.
 * With a `target` only its own nodes count as such ([AxNode.ofTarget]); without one, every node does.
 *
 * `root` comes from [readWindows], so the cache is empty when the walk starts. A child that is not
 * in it is fetched with its batch in the same call ([FETCH]): nothing older than this walk gets in.
 * ponytail: an event handled at the same moment can still put one node back that is a few
 * milliseconds old. If that ever shows, refresh() every password node after the walk.
 */
@Suppress("DEPRECATION") // isChecked: getChecked() is API 36, minSdk is 34
fun readTree(root: AccessibilityNodeInfo, target: String?, passwords: MutableList<Rect>): AxNode {
    var count = 0
    fun node(n: AccessibilityNodeInfo): AxNode {
        if (++count > Tuning.TREE_NODE_LIMIT) throw TreeUnreadable("more than ${Tuning.TREE_NODE_LIMIT} nodes")
        val b = Rect().also(n::getBoundsInScreen)
        val rect = listOf(b.left, b.top, b.width(), b.height())
        val ofTarget = target == null || n.packageName?.toString() == target
        if (secret(n)) {
            passwords += b
            return AxNode(role = "field", secure = true, ofTarget = ofTarget, rect = rect, handle = n)
        }
        val kids = (0 until n.childCount).map { i ->
            node(child(n, i) ?: throw TreeUnreadable("a node went away while it was read"))
        }
        val role = if (n.isImportantForAccessibility) role(n) else ""
        val field = role == "field" || role == "combobox"
        val text = n.text?.toString()?.cut()
        return AxNode(
            role = role,
            title = if (field) null else text,
            label = n.contentDescription?.toString()?.cut(),
            placeholder = n.hintText?.toString()?.cut(),
            id = n.viewIdResourceName?.cut(),
            value = when {
                field -> text.takeUnless { n.isShowingHintText }
                n.isCheckable -> if (n.isChecked) "checked" else "unchecked"
                else -> n.stateDescription?.toString()?.cut()
            },
            enabled = n.isEnabled,
            ofTarget = ofTarget,
            rect = rect,
            children = kids,
            handle = n,
        )
    }
    return node(root)
}

private fun String.cut() = if (length > Tuning.TEXT_LIMIT) take(Tuning.TEXT_LIMIT) else this

/**
 * Where a window's picture goes on the frame: the screen position of the picture's top-left corner,
 * or null when it cannot be placed, and the window then stays black. `onScreen` and `inWindow` are
 * the window's root node in screen and in window coordinates; the picture is `w` x `h`.
 */
internal fun place(onScreen: Rect, inWindow: Rect, w: Int, h: Int): Point? {
    // A window shown at another size than its own (zoomed, or in the middle of an animation): its
    // picture is not scaled, so its masks would not be where its fields are.
    if (onScreen.width() != inWindow.width() || onScreen.height() != inWindow.height()) return null
    // A picture is as large as its window, or larger by the surface insets of a floating window (its
    // shadow), the same on every side: 648x868 for a 480x700 dialog, measured.
    val inset = w - onScreen.width()
    if (inset < 0 || inset % 2 != 0 || inset != h - onScreen.height()) return null
    // The window's own corner, not the root's bounds as they are: a window that slides its content up
    // for the keyboard reports them moved by the slide, and its surface stays where it was.
    return Point(onScreen.left - inWindow.left - inset / 2, onScreen.top - inWindow.top - inset / 2)
}

/** With UNINTERRUPTIBLE the app answers with the node and its batch at once; without it the batch comes later, and can be stale by then. */
private const val FETCH = AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID or AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

/**
 * Child `i` of `n`, fetched with its batch; null when it is gone.
 *
 * Android answers such a fetch with nothing when another reader (a second thread of this app, another accessibility
 * service) asks the same app for the same node at the same moment: the app answers the fetch that waits out of the
 * other's result, as one node, and a fetch with UNINTERRUPTIBLE only takes a list (README, "Device facts"). So a
 * null is asked once more without a batch: that fetch takes the one node. A node that is gone is null both times.
 */
internal fun child(n: AccessibilityNodeInfo, i: Int): AccessibilityNodeInfo? = n.getChild(i, FETCH) ?: n.getChild(i, 0)

/**
 * A password field: marked as one, or typed as one. A "show password" switch takes the mark away
 * (isPassword turns false and the text becomes readable) and leaves the input type.
 * ponytail: not the "visible password" type, which apps also give to ordinary fields to switch
 * suggestions off; and a field without an input type (Compose, web pages) is known by its mark only.
 */
private fun secret(n: AccessibilityNodeInfo): Boolean {
    if (n.isPassword) return true
    val variation = n.inputType and InputType.TYPE_MASK_VARIATION
    return when (n.inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

/** A role from the node's class and properties (elements.py's set); "" is not listed. */
private fun role(n: AccessibilityNodeInfo): String {
    val cls = n.className?.toString().orEmpty()
    return when {
        n.isEditable || cls.endsWith("EditText") -> "field"
        n.isCheckable -> if (cls.endsWith("RadioButton")) "radio" else "checkbox"
        cls.endsWith("Spinner") -> "combobox"
        cls.endsWith("SeekBar") || cls.endsWith("RatingBar") || n.rangeInfo != null -> "slider"
        cls.endsWith("WebView") -> "document"
        n.isClickable || n.isLongClickable -> "button"
        cls.endsWith("ImageView") && n.contentDescription != null -> "image"
        !n.text.isNullOrBlank() -> "text"
        else -> ""
    }
}

// ---- frames ----------------------------------------------------------------------------------

/**
 * Frames and the element tree for one scope: Whole phone (`target` null) or This app.
 * [grab] and [tree] are called from the session's dispatcher, never at the same time.
 */
class Screen(
    private val service: FreefallService,
    val target: Target?,
    /** How one tree is read; tests hand in one that fails, to see that no frame comes (rule 4). */
    private val walk: (AccessibilityNodeInfo, String?, MutableList<Rect>) -> AxNode = ::readTree,
    /** How one window's screenshot is asked for; tests hand in one that never answers. */
    private val shootWindow: (Int, Executor, AccessibilityService.TakeScreenshotCallback) -> Unit = service::takeScreenshotOfWindow,
) : Capture, Accessibility {
    private val own = service.packageName

    /** Window ids drawn into the latest frame: [tree] walks only these. */
    @Volatile private var drawn: List<Int> = emptyList()

    /** The last refusal code from the platform, for logs and tests. */
    @Volatile var lastRefusal: Int? = null; private set

    /**
     * Why the last look gave no frame, in plain words: the user reads it when a task gets no picture
     * (FreefallService.begin), and it is in the log. Null after a frame.
     */
    @Volatile var why: String? = null; internal set
    private var logged: String? = null

    /** By window id: since when (uptime) it could not be laid down. */
    private val unplaced = mutableMapOf<Int, Long>()

    private fun no(reason: String): Frame? { why = reason; return null }

    /**
     * True while a window that cannot be laid down now gets time ([Tuning.OPENING_MS]): most often it is opening
     * or closing, and the next look can. A frame with a black hole there hides what the last step opened: seen
     * with a real model, which then tapped beside a dialog it could not see, or did the step again.
     */
    private fun opening(w: Win): Boolean {
        val now = SystemClock.uptimeMillis()
        return now - unplaced.getOrPut(w.id) { now } < Tuning.OPENING_MS
    }

    /**
     * A window for a message: its kind, its app and its place. Its title only when it has no app to
     * name it by: the title of an app's window can be what that app shows, and reasons go to the log.
     */
    private fun name(w: Win): String {
        val kind = when (w.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> "the app window"
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "the keyboard window"
            AccessibilityWindowInfo.TYPE_SYSTEM -> "the system window"
            else -> "the window of type ${w.type}"
        }
        return kind + (w.pkg?.let { " of $it" } ?: w.title?.let { " \"$it\"" } ?: "") + " at ${w.bounds.toShortString()}"
    }

    private fun displayRect(): Rect = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    /** Where the status bar is, or comes when an app that hides it is swiped. */
    private fun statusBar(): Rect = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.run {
        Rect(bounds).apply { bottom = top + windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top }
    }

    /**
     * One look. After one that gave no frame the trigger makes the next (FreefallService.runCaptures), stamped anew:
     * a second look in here had the first one's time, from before a press it already showed, and the brain told its
     * model that the press had changed nothing.
     */
    override suspend fun grab(): Frame? {
        val f = try { look() } catch (e: Late) { no("${e.message}") }
        if (f != null) why = null
        note()
        return f
    }

    /** The reason in the log, once for each run of looks that fail the same way. */
    private fun note() {
        if (why != null && why != logged) Log.w(TAG, "no frame: $why")
        logged = why
    }

    /** One look at the screen: a frame, null when none can be made now, [Late] when it ran out of time. */
    private suspend fun look(): Frame? {
        // The platform limits each window to one screenshot per ~333 ms (measured). That wait is here and
        // not between the two reads below, which have to be close together.
        delay(service.lastScreenshotAt + Tuning.SCREENSHOT_SPACING_MS - SystemClock.uptimeMillis())
        if (!service.screenUsable()) return no("the phone is locked or its screen is off") // rule 11
        val start = SystemClock.uptimeMillis()
        val display = displayRect()
        val before = service.readWindows() ?: return no("Android gave no list of windows")
        // One that went away gets its moment anew when it is back: the notification shade keeps its id.
        unplaced.keys.retainAll(before.map { it.id }.toSet())
        val scope = visibleScope(before, display, own, target?.pkg, service.ownRects)
        if (scope.region.isEmpty) return no(target?.let { "${it.label} is not on screen" } ?: "Freefall's own windows cover the screen")
        val wins = scope.draws.map { it.first }
        val seen = layout(wins) ?: return null
        // The short limit holds while a password field is on screen. With none at either read the look may
        // take longer (Tuning.LOOK_MAX_PLAIN_MS has why, and what that gives up).
        val field = seen.any { it.size > 2 }
        val limit = if (field) Tuning.LOOK_MAX_MS else Tuning.LOOK_MAX_PLAIN_MS
        val rule = "the limit is $limit ms" + if (field) " while a password field is on screen" else ""
        val read1 = SystemClock.uptimeMillis()
        if (read1 - start + Tuning.SETTLE_MS >= limit) throw Late("the first read of the screen took ${read1 - start} ms (${wins.size} windows); $rule")
        // A keyboard shows each key as it is pressed, which spells a password out: while a password field
        // is on screen, keyboards are left out of the frame. Also while a screen of this app is on screen: its
        // API key field is a password field, but in a window no frame shows, so not in `seen` (rules 5 and 9).
        val secrets = field || before.any { it.pkg == own && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        // A screen follows its tree by a few display frames. Without this wait a picture could still show
        // a password field where the tree no longer has it.
        // ponytail: an app that takes longer than this to draw its next screen can show the old one. If
        // that ever shows, keep each mask for a second after its field was last seen.
        delay(Tuning.SETTLE_MS)
        // What goes into the frame, lowest window first. Every picture is asked for before anything large
        // is allocated (the frame's bitmap, a picture's copy): see shot() for why.
        val pieces = mutableListOf<Piece>()
        var early: String? = null // a window gets time: no frame from this look
        var out: Bitmap? = null
        try {
            // ponytail: one picture after the other, 15 to 100 ms each. Ask for them together if frames must come faster.
            scope.draws.forEachIndexed { i, (w, clip) ->
                if (secrets && w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    // No picture of it at all (a key's pop-up can be anywhere in its window); black where it takes touches.
                    pieces += Piece(i, Region(clip).apply { op(w.touchable, Region.Op.INTERSECT) }, null)
                    return@forEachIndexed
                }
                val (onScreen, inWindow) = seen[i]
                // The window itself on screen (see place): the part of the frame that is its to fill.
                val at = Rect(onScreen).apply { offset(-inWindow.left, -inWindow.top) }
                val area = Region(clip).apply { op(at, Region.Op.INTERSECT) }
                if (area.isEmpty) return@forEachIndexed
                val shot = shot(name(w), start + limit) { ex, cb -> shootWindow(w.id, ex, cb) }
                if (shot == null) {
                    // Refused because Android has no surface of it: not yet, or no more. A protected one stays black.
                    if (lastRefusal in NO_SURFACE && opening(w)) early = "${name(w)} has no picture yet"
                    else Log.w(TAG, "window ${w.id} (${w.pkg}) left black: no picture")
                }
                pieces += Piece(i, area, shot)
            }
            // Nothing may have changed while the pictures were taken: not the window list, not where a window
            // is, not a password field (moved, come or gone). The wait above keeps a picture from showing a
            // state older than the first read; this keeps it from showing a newer one.
            val shots = SystemClock.uptimeMillis()
            val after = service.readWindows() ?: return no("Android gave no list of windows")
            if (shape(after) != shape(before)) return no("a window opened, closed or moved while the screen was read")
            val again = layout(wins.map { w -> after.first { it.id == w.id } }) ?: return null
            if (again != seen) return no("a window or a password field moved while the screen was read")
            // Two reads that agree say where a field was at each of them, not in between. Seen on the emulator:
            // a field jumped away after the first read, a lost answer made the look 600 ms long, and by the
            // second read the field was back, in a picture that had it far from its mask. So a look has a limit.
            // ponytail: a field that is away for less than the limit can still show. If that matters, also
            // give no frame when a window sent a change event between the two reads.
            val took = SystemClock.uptimeMillis() - start
            // The numbers a phone's limits are set by (Tuning): in the log for every look, and in the reason.
            val times = "$took ms: ${wins.size} windows, read ${read1 - start}, wait and pictures ${shots - read1}, read ${start + took - shots}"
            if (took > limit) throw Late("reading the screen took $times; $rule")
            if (!service.screenUsable()) return no("the phone is locked or its screen is off") // rule 11: the phone can lock while the pictures are taken
            Log.i(TAG, "look $times")
            out = Bitmap.createBitmap(display.width(), display.height(), Bitmap.Config.ARGB_8888)
            out.eraseColor(Color.BLACK)
            val canvas = Canvas(out)
            val black = Paint().apply { color = Color.BLACK }
            val placed = mutableListOf<Win>()
            for (p in pieces) {
                val w = wins[p.i]
                val (onScreen, inWindow) = seen[p.i]
                val shot = p.shot?.let { copy(it) ?: throw Late("the picture of ${name(w)} could not be copied") }
                val corner = shot?.let { place(onScreen, inWindow, it.width, it.height) }
                if (shot == null || corner == null) {
                    if (shot != null) {
                        val size = "its ${shot.width}x${shot.height} picture cannot be placed " +
                            "(shown as ${onScreen.width()}x${onScreen.height()}, is ${inWindow.width()}x${inWindow.height()})"
                        shot.recycle()
                        if (opening(w)) early = "${name(w)} is still opening or closing: $size"
                        else Log.w(TAG, "window ${w.id} (${w.pkg}) left black: $size")
                    }
                    // Black, so that nothing under this window shows where it is.
                    canvas.drawPath(p.area.boundaryPath, black)
                    continue
                }
                drawClipped(canvas, shot, corner.x, corner.y, p.area)
                placed += w
            }
            placed.forEach { unplaced.remove(it.id) }
            early?.let { return no(it) }
            seen.forEach { rects -> rects.drop(2).forEach { canvas.drawRect(it, black) } }
            drawn = placed.map { it.id }
            return encode(out, display, if (target == null) null else placed.size)
        } finally {
            pieces.forEach { it.shot?.hardwareBuffer?.close() }
            out?.recycle()
        }
    }

    /** One window's part of a frame (`i` counts the scope's windows): its picture, or null where `area` stays black. */
    private class Piece(val i: Int, val area: Region, val shot: AccessibilityService.ScreenshotResult?)

    /** A software copy of a picture (a software canvas cannot draw a hardware one), its buffer closed; null when it cannot be made. */
    private fun copy(r: AccessibilityService.ScreenshotResult): Bitmap? = r.hardwareBuffer.use { hb ->
        Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.let { hw -> hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() } }
    }

    /**
     * For each window: its root's bounds on screen, the same in the window's own coordinates, then
     * its password fields. Null when a tree cannot be read. The system places all of them with the
     * same copy of the window's position, so a picture laid down by the first two is under its masks.
     */
    private fun layout(ws: List<Win>): List<List<Rect>>? = ws.map { w ->
        try {
            // ponytail: one window that cannot be read stops every frame, in Whole phone scope too. If a phone
            // has such a window all the time, leave that one black instead: no picture of it is taken then.
            val root = w.root ?: throw TreeUnreadable("it gives Android nothing to read")
            val fields = mutableListOf<Rect>()
            walk(root, null, fields)
            listOf(Rect().also(root::getBoundsInScreen), Rect().also(root::getBoundsInWindow)) + fields
        } catch (e: TreeUnreadable) {
            why = "${name(w)} cannot be read (${e.message})"
            return null
        }
    }

    override suspend fun tree(): List<AxNode> {
        try {
            if (!service.screenUsable()) throw TreeUnreadable("screen off or locked") // rule 11
            val ws = service.readWindows() ?: throw TreeUnreadable("no window list")
            val ids = drawn
            // Left out: a keyboard's keys, which spell what is typed (`type` types), and the status bar, whose icons
            // Android 14 describes with the titles of notifications: the picture does not show those.
            if (target == null) return uncovered(ws, displayRect(), own, service.ownRects).mapNotNull { (w, part) ->
                if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM) part.op(statusBar(), Region.Op.DIFFERENCE)
                if (w.id !in ids || w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || part.isEmpty) null
                else walk(w.root ?: throw TreeUnreadable("no root"), null, mutableListOf()).shownIn(part)
            }
            return ws.filter { it.id in ids }.reversed().mapNotNull { w ->
                val root = w.root ?: throw TreeUnreadable("no root")
                if (w.pkg != target.pkg) null else walk(root, target.pkg, mutableListOf())
            }
        } catch (e: TreeUnreadable) {
            // Whole phone sends the frame without the list (Session.captureOnce); This app sends neither.
            if (target == null) Log.w(TAG, "no list of controls: ${e.message}")
            else why = "${target.label} cannot be read for its list of controls (${e.message})"
            throw e
        }
    }

    /** Element lines, after `:core`'s re-check (Acting.kt). */
    override suspend fun act(node: AxNode, action: AxAction, text: String?): String = service.act(target, node, action, text)

    private fun drawClipped(canvas: Canvas, shot: Bitmap, left: Int, top: Int, clip: Region) {
        canvas.save()
        canvas.clipPath(clip.boundaryPath)
        canvas.drawBitmap(shot, left.toFloat(), top.toFloat(), null)
        canvas.restore()
        shot.recycle()
    }

    private fun encode(full: Bitmap, display: Rect, windows: Int?): Frame {
        val scale = minOf(1.0, Tuning.FRAME_LONG_EDGE.toDouble() / maxOf(full.width, full.height))
        val w = Math.round(full.width * scale).toInt()
        val h = Math.round(full.height * scale).toInt()
        val small = if (scale < 1.0) Bitmap.createScaledBitmap(full, w, h, true) else full
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, Tuning.JPEG_QUALITY, it) }.toByteArray()
        if (small !== full) small.recycle()
        return Frame(jpeg, w, h, listOf(0.0, 0.0, display.width().toDouble(), display.height().toDouble()), windows)
    }

    /** What the platform answered: a picture or a refusal code. */
    private class Shot(val picture: AccessibilityService.ScreenshotResult?, val refusal: Int?)

    /**
     * One window's picture, taken after this call began: a hardware buffer, which the caller closes.
     * Null when refused (secure, or another reason: that window stays black); [Late] when no answer
     * came by `until` (uptime ms) or the platform says "too soon".
     *
     * The platform loses the answer to a window screenshot when this process collects garbage while
     * the answer is on its way: nothing holds the platform's listener (README, "Device facts"), and
     * it says so only 5 s later. A large allocation starts a collection, so [look] makes none between
     * its first request and its last answer (README, "Device facts", has the numbers).
     * ponytail: a collection started by something else still loses an answer now and then, and that
     * costs the rest of the look's time and a second look.
     */
    private suspend fun shot(key: String, until: Long, call: (Executor, AccessibilityService.TakeScreenshotCallback) -> Unit): AccessibilityService.ScreenshotResult? {
        // A lost answer never comes: not the whole of a long look is spent waiting for it.
        val left = minOf(until - SystemClock.uptimeMillis(), Tuning.PICTURE_WAIT_MS)
        if (left <= 0) throw Late("the look's time was up before the picture of $key was asked for")
        service.lastScreenshotAt = SystemClock.uptimeMillis()
        service.screenshots.incrementAndGet()
        val got = withTimeoutOrNull(left) {
            suspendCancellableCoroutine<Shot> { c ->
                call(callbacks, object : AccessibilityService.TakeScreenshotCallback {
                    // An answer that comes after the wait ended is dropped, and its picture freed.
                    override fun onSuccess(r: AccessibilityService.ScreenshotResult) =
                        c.resume(Shot(r, null)) { _, late, _ -> late.picture?.hardwareBuffer?.close() }

                    override fun onFailure(errorCode: Int) = c.resume(Shot(null, errorCode))
                })
            }
        } ?: throw Late("the picture of $key did not come within $left ms")
        got.picture?.let { return it }
        lastRefusal = got.refusal
        if (got.refusal == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) throw Late("Android refused the picture of $key as too soon after the last one")
        Log.w(TAG, "screenshot of $key refused: code ${got.refusal}")
        return null
    }

    /** The look ran out of time (no answer, "too soon", too long between its reads): no frame from it, not a black window. */
    private class Late(why: String) : Exception(why)

    private companion object {
        const val TAG = "Freefall"
        val NO_SURFACE = setOf(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR, AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW)
        val callbacks = Executors.newSingleThreadExecutor { Thread(it, "freefall-screenshots") }
    }
}
