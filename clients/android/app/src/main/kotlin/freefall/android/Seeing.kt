package freefall.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Region
import android.view.Display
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
)

/** The visible scope, and in This app scope the target windows to draw, lowest first, each with its clip. */
class Scope(val region: Region, val draws: List<Pair<Win, Region>>)

/**
 * The one function that decides what the model may see (frames) and touch (Phase 5's guard).
 *
 * Whole phone (`target` null): the display minus every window of this app (`own`) and the `extra`
 * rectangles. This app: the parts of the target's windows that no window above covers (another
 * app's by its touchable region, this app's by its bounds and touchable region), minus `extra`.
 * A window whose package is unknown is another app's. `windows` are in any order.
 */
fun visibleScope(windows: List<Win>, display: Rect, own: String, target: String?, extra: List<Rect>): Scope {
    fun ownArea(w: Win) = Region(w.touchable).apply { op(w.bounds, Region.Op.UNION) }
    val cut = Region().apply { extra.forEach { op(it, Region.Op.UNION) } }
    if (target == null) {
        val r = Region(display)
        windows.filter { it.pkg == own }.forEach { r.op(ownArea(it), Region.Op.DIFFERENCE) }
        r.op(cut, Region.Op.DIFFERENCE)
        return Scope(r, emptyList())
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

/** The screen's windows, top first; null when the list cannot be read. */
fun AccessibilityService.readWindows(): List<Win>? {
    val ws = try { windows } catch (_: RuntimeException) { return null }
    if (ws.isEmpty()) return null
    return ws.map { w -> win(w) }.sortedByDescending { it.layer }
}

private fun win(w: AccessibilityWindowInfo): Win {
    val root = w.root
    val bounds = Rect().also(w::getBoundsInScreen)
    val touchable = Region().also(w::getRegionInScreen)
    return Win(w.id, w.type, w.layer, root?.packageName?.toString(), bounds, touchable, root)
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
 */
@Suppress("DEPRECATION") // isChecked: getChecked() is API 36, minSdk is 34
fun readTree(root: AccessibilityNodeInfo, target: String?, passwords: MutableList<Rect>): AxNode {
    var count = 0
    fun node(n: AccessibilityNodeInfo): AxNode {
        if (++count > Tuning.TREE_NODE_LIMIT) throw TreeUnreadable("more than ${Tuning.TREE_NODE_LIMIT} nodes")
        val b = Rect().also(n::getBoundsInScreen)
        val rect = listOf(b.left, b.top, b.width(), b.height())
        val ofTarget = target != null && n.packageName?.toString() == target
        if (n.isPassword) {
            passwords += b
            return AxNode(role = "field", secure = true, ofTarget = ofTarget, rect = rect, handle = n)
        }
        val kids = (0 until n.childCount).map { i ->
            node(n.getChild(i) ?: throw TreeUnreadable("a node went away while it was read"))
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
) : Capture, Accessibility {
    private val own = service.packageName

    /** Window ids drawn into the latest frame (This app): [tree] walks only these. */
    @Volatile private var drawn: List<Int> = emptyList()

    /** The last refusal code from the platform, for logs and tests. */
    @Volatile var lastRefusal: Int? = null; private set

    private fun displayRect(): Rect = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    override suspend fun grab(): Frame? {
        val display = displayRect()
        val before = service.readWindows() ?: return null
        val scope = visibleScope(before, display, own, target?.pkg, service.ownRects)
        if (scope.region.isEmpty) return null
        val out = Bitmap.createBitmap(display.width(), display.height(), Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.BLACK)
        val canvas = Canvas(out)
        val masks = mutableListOf<Rect>()
        val walked: List<Win>
        var count: Int? = null
        try {
            if (target == null) {
                // Every listed window but this app's: their password fields are in the display shot.
                walked = before.filter { it.pkg != own }
                if (!passwords(walked, masks)) return null
                val shot = shot("display") { ex, cb -> service.takeScreenshot(Display.DEFAULT_DISPLAY, ex, cb) } ?: return null
                if (shot.width != display.width() || shot.height != display.height()) { shot.recycle(); return null }
                drawClipped(canvas, shot, 0, 0, scope.region)
            } else {
                walked = mutableListOf()
                for ((w, clip) in scope.draws) {
                    if (!passwords(listOf(w), masks)) return null
                    val shot = shot("window ${w.id}") { ex, cb -> service.takeScreenshotOfWindow(w.id, ex, cb) } ?: continue
                    // A floating window's picture includes its surface insets (its shadow), the same on each
                    // side: 648x868 for a 480x700 dialog, measured. Another size cannot be placed: it stays black.
                    // Whatever is drawn is clipped to the window's bounds in the scope anyway.
                    val dx = shot.width - w.bounds.width()
                    val dy = shot.height - w.bounds.height()
                    if (dx < 0 || dy < 0 || dx % 2 != 0 || dy % 2 != 0) { shot.recycle(); continue }
                    drawClipped(canvas, shot, w.bounds.left - dx / 2, w.bounds.top - dy / 2, clip)
                    walked += w
                }
                count = walked.size
            }
            // The screen must not have changed shape while it was read, and the password fields
            // are read again after the pictures: a field that moved in between is masked at both places.
            val after = service.readWindows() ?: return null
            if (shape(after) != shape(before)) return null
            val ids = walked.map { it.id }.toSet()
            if (!passwords(after.filter { it.id in ids }, masks)) return null
            val black = Paint().apply { color = Color.BLACK }
            masks.forEach { canvas.drawRect(it, black) }
            drawn = walked.map { it.id }
            return encode(out, display, count)
        } catch (_: Late) {
            return null
        } finally {
            out.recycle()
        }
    }

    /** Collect the password fields of `ws`; false when a tree cannot be read. */
    private fun passwords(ws: List<Win>, into: MutableList<Rect>): Boolean = try {
        ws.forEach { walk(it.root ?: throw TreeUnreadable("no root"), null, into) }
        true
    } catch (_: TreeUnreadable) {
        false
    }

    override suspend fun tree(): List<AxNode> {
        val t = target ?: return emptyList()
        val ws = service.readWindows() ?: throw TreeUnreadable("no window list")
        val ids = drawn
        return ws.filter { it.id in ids }.reversed().mapNotNull { w ->
            val root = w.root ?: throw TreeUnreadable("no root")
            if (w.pkg != t.pkg) null else walk(root, t.pkg, mutableListOf())
        }
    }

    // ponytail: element actions come with Phase 5 (executor and re-check).
    override suspend fun act(node: AxNode, action: AxAction, text: String?): String = throw DeviceError("bad_command: acting comes in a later version")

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

    /**
     * One screenshot, taken after this call began: a software copy, the hardware buffer closed.
     * Null when refused (secure, or another reason: that window stays black); [Late] when it timed
     * out or is still "too soon" after one more try (no frame). The platform limits each display and each window to one
     * screenshot per ~333 ms (measured, README): calls for one `key` are spaced, and a "too soon"
     * is tried once more after the spacing.
     */
    private suspend fun shot(key: String, call: (java.util.concurrent.Executor, AccessibilityService.TakeScreenshotCallback) -> Unit): Bitmap? {
        repeat(2) {
            service.paceScreenshot(key)
            service.screenshots.incrementAndGet()
            var refused: Int? = null
            val got = withTimeoutOrNull(Tuning.SCREENSHOT_TIMEOUT_MS) {
                suspendCancellableCoroutine { c ->
                    call(callbacks, object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                            val hb = r.hardwareBuffer
                            val copy = try {
                                Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.let { hw -> hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() } }
                            } finally {
                                hb.close()
                            }
                            c.resume(copy)
                        }

                        override fun onFailure(errorCode: Int) {
                            refused = errorCode
                            lastRefusal = errorCode
                            c.resume(null)
                        }
                    })
                }
            }
            if (got != null) return got
            if (refused == null) throw Late() // timed out, or no picture in the answer
            if (refused != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) return null
        }
        throw Late() // still "too soon"
    }

    /** No picture in time, or still "too soon": no frame at all (not a black window). */
    private class Late : Exception()

    private companion object {
        val callbacks = Executors.newSingleThreadExecutor { Thread(it, "freefall-screenshots") }
    }
}

/** Waits until this service's last screenshot of `key` (a display or a window) is [Tuning.SCREENSHOT_SPACING_MS] old. */
private suspend fun FreefallService.paceScreenshot(key: String) {
    val wait = (lastScreenshotAt[key] ?: 0L) + Tuning.SCREENSHOT_SPACING_MS - System.nanoTime() / 1_000_000
    if (wait > 0) delay(wait)
    lastScreenshotAt[key] = System.nanoTime() / 1_000_000
}
