package freefall.android

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.widget.CompoundButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import freefall.core.Gesture
import freefall.core.Heard
import freefall.core.Hooks
import freefall.core.Ink
import freefall.core.Line
import freefall.core.Mode
import freefall.core.Recogniser
import freefall.core.TaskUpdated
import freefall.core.VoiceOff
import freefall.core.parseLine
import freefall.core.route
import freefall.core.steered
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Phase 6 (Phase 7 adds the consent question): the companion bubble with its Stop button, the task box, the confirmation pill and the
 * ink layer. Every one is a TYPE_ACCESSIBILITY_OVERLAY window of the service, which needs no
 * "display over other apps" permission. Phase 13: Material views in the app's own theme, through [look].
 *
 * Views and the fields marked "main" are touched on the main thread only. Hooks come from the
 * session's threads and post to it; nothing here makes the main thread wait for the session.
 * [FreefallService] makes one in `onServiceConnected`, sets it as its hooks and closes it in `onDestroy`.
 *
 * Rule 5: every window here that takes touches is in `service.ownRects` before it shows, and
 * follows it when it moves. The ink layer takes no touches, so it is in no window list and no frame.
 */
class Overlay(
    private val service: FreefallService,
    /** How a window is added; tests hand in one that throws, to see that rules 6 and 7 hold. */
    private val addWindow: (View, WindowManager.LayoutParams) -> Unit = service.getSystemService(WindowManager::class.java)::addView,
) : Hooks {
    enum class State { Idle, Listening, Thinking, Working, Paused, Error, Done }

    // main
    var state = State.Idle; private set
    var step: String? = null; private set
    var caption: String? = null; private set
    /** The last task failed: its error stays up until the next task starts. */
    private var failed = false
    /** The task said something and has done nothing since: that is its answer. */
    private var answered = false

    private val wm = service.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e(TAG, "overlay", e) })
    /** task() calls started from the task box; Stop cancels them (a task still being set up). */
    private val pending: MutableSet<Job> = ConcurrentHashMap.newKeySet()
    @Volatile private var closed = false

    private val dm = service.resources.displayMetrics
    private fun dp(v: Number) = (v.toFloat() * dm.density).roundToInt()
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, dm)
    private fun display(): Rect = wm.maximumWindowMetrics.bounds

    /** main: the display our windows were last fitted to ([refit]). */
    private var fitted = display()

    private fun ui(block: () -> Unit) {
        main.post { if (!closed) try { block() } catch (e: Exception) { Log.w(TAG, "overlay view", e) } }
    }

    // ---- own windows and their rectangles (main) ----------------------------------------------

    private class Shown(val lp: WindowManager.LayoutParams) { var off: Point? = null; var rect = Rect(); var odd = 0 }

    /** This app's windows that take touches. The ink layer is not here: it takes none. */
    private val shown = mutableMapOf<View, Shown>()
    private val listened: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    private fun publish() { service.ownRects = shown.values.map { Rect(it.rect) } }

    private fun params(flags: Int) = WindowManager.LayoutParams(
        0, 0, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START; fitInsetsTypes = 0
        // A window that moves and changes size at once goes to its new place in one step. Android's own way is to
        // slide it there, and touches follow the sliding window: with Stop coming in above the bubble the slide
        // took 0.3 s, and in its first 0.1 s a touch on the text reached Stop and one on Stop's place the app
        // underneath (measured with animations on, review of phase 10; the device tests run with them off).
        // README, "Device facts".
        setCanPlayMoveAnimation(false)
    }

    /** How far right of and below its params the system can put a window of ours: the status bar and the display cutout (README, "Device facts"). */
    private fun insets(): Point = wm.currentWindowMetrics.windowInsets
        .getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).let { Point(it.left, it.top) }

    /**
     * The status bar's lower edge as a y of our windows' params: the system puts them below a cutout by itself, and
     * not below the bar (README, "Where an overlay lands"). 0 upright on a phone whose cutout is as high as its bar.
     */
    private fun underBar(): Int = wm.currentWindowMetrics.windowInsets.let {
        (it.getInsets(WindowInsets.Type.statusBars()).top - it.getInsets(WindowInsets.Type.displayCutout()).top).coerceAtLeast(0)
    }

    /** The same for one window: as measured, else [insets]. */
    private fun offset(s: Shown): Point = s.off ?: insets()

    /** Where the window at `s.lp` is on screen; before it is measured, also as far right and down as [insets]. */
    private fun predicted(s: Shown): Rect {
        val r = Rect(s.lp.x, s.lp.y, s.lp.x + s.lp.width, s.lp.y + s.lp.height)
        val off = s.off
        if (off != null) r.offset(off.x, off.y) else insets().let { r.right += it.x; r.bottom += it.y } // not measured yet: both places are own
        return r
    }

    private fun size(v: View, lp: WindowManager.LayoutParams, room: Rect = display()) {
        // Measured again at the width the window will have: wrapped text is taller there than in the first pass
        // (measured, phase 10), and the bubble's Stop got only what was left of a window sized from that pass.
        val tall = View.MeasureSpec.makeMeasureSpec(room.height(), View.MeasureSpec.AT_MOST)
        v.measure(View.MeasureSpec.makeMeasureSpec(room.width(), View.MeasureSpec.AT_MOST), tall)
        v.measure(View.MeasureSpec.makeMeasureSpec(v.measuredWidth, View.MeasureSpec.EXACTLY), tall)
        lp.width = v.measuredWidth
        lp.height = v.measuredHeight
    }

    /** Keeps the window inside the display at the place the system really gives it (rule 7: Stop cannot leave the screen). */
    private fun place(s: Shown, x: Int, y: Int) {
        val d = display(); val o = offset(s)
        s.lp.x = x.coerceIn(0, (d.width() - s.lp.width - o.x).coerceAtLeast(0))
        s.lp.y = y.coerceIn(0, (d.height() - s.lp.height - o.y).coerceAtLeast(0))
    }

    /** Shows a window that takes touches; its rectangle is own before it shows (rule 5). Throws when it cannot be shown. */
    private fun show(v: View, x: Int, y: Int, flags: Int, soft: Int = 0, room: Rect = display()) {
        val lp = params(flags).apply { softInputMode = soft }
        size(v, lp, room)
        val s = Shown(lp)
        place(s, x, y)
        s.rect = predicted(s)
        shown[v] = s
        publish()
        try { addWindow(v, lp) } catch (e: Exception) { shown.remove(v); publish(); throw e }
        if (listened.add(v)) v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> exact(v) }
    }

    /**
     * The window's real place, from the view (an overlay can land lower than asked: README, "Device facts").
     * A place that the params and [insets] cannot explain is not believed: after a turn the system can tell the
     * view its old place late, when the window has already moved (README, "Device facts"). Then both places are
     * own (rule 5), and the system is asked again.
     */
    private fun exact(v: View) {
        val s = shown[v] ?: return
        if (!v.isAttachedToWindow) return
        val p = IntArray(2).also(v::getLocationOnScreen)
        val at = Rect(p[0], p[1], p[0] + v.width, p[1] + v.height)
        val off = Point(p[0] - s.lp.x, p[1] - s.lp.y)
        if (off == s.off || insets().let { off.x in 0..it.x && off.y in 0..it.y }) { s.off = off; s.rect = at; s.odd = 0 }
        else {
            s.off = null; s.rect = at.apply { union(predicted(s)) }
            // ponytail: REMEASURE_TRIES in a row, then both places stay own until the window is moved or the display turns.
            if (s.odd++ < Tuning.REMEASURE_TRIES) {
                Log.i(TAG, "a window at ${p[0]}, ${p[1]} was put at ${s.lp.x}, ${s.lp.y}: laid out again")
                v.post { if (shown[v] === s && v.isAttachedToWindow) wm.updateViewLayout(v, s.lp) }
            }
        }
        publish()
    }

    /** Moves or resizes a shown window. Both places are own until it has moved. */
    private fun move(v: View, x: Int, y: Int, room: Rect = display()) {
        val s = shown[v] ?: return
        size(v, s.lp, room)
        place(s, x, y)
        s.rect = Rect(s.rect).apply { union(predicted(s)) }
        publish()
        wm.updateViewLayout(v, s.lp)
        // ponytail: the new place alone from the next main-loop turn, which can be a display frame before
        // the window is there. Keep the union until the window list shows the move if that ever matters.
        v.post { if (shown[v] === s) { s.rect = predicted(s); publish() } }
    }

    private fun hide(v: View) {
        if (shown.remove(v) == null) return
        try { wm.removeViewImmediate(v) } catch (e: Exception) { Log.w(TAG, "remove", e) }
        publish()
    }

    /**
     * The display turned or changed size: every window of ours goes back inside it, at the same share of it.
     * Until then Stop could be off the screen (rule 7). Marks placed for the old display go.
     */
    fun refit() = ui {
        val old = fitted; val d = display()
        if (d == old) return@ui
        fitted = d
        Log.i(TAG, "display $old -> $d")
        inkView?.clear()
        for ((v, s) in shown.toList()) {
            s.off = null; s.odd = 0 // measured on the old display
            if (v === bubble.stop) continue // by its own rule below
            val right = s.lp.x + s.lp.width + offset(s).x >= old.width() - 1
            move(v, if (right) d.width() else s.lp.x * d.width() / old.width(), s.lp.y * d.height() / old.height())
        }
        // Stop again above the bubble, on the screen (rule 7).
        if (shown[bubble.stop] != null) { roomForStop(); stopAt().let { move(bubble.stop, it.x, it.y) } }
        // The pill and the consent question again, by their own rules: they must not land on Stop.
        pill?.root?.let { r -> if (shown[r] != null) pillAt(r).let { move(r, it.x, it.y) } }
        question?.root?.let { r -> if (shown[r] != null) questionRoom().let { room -> move(r, questionX(r, room), questionY(r, room), room) } }
        // The system moves the windows too while it turns, and can report an old place late: their real places once that is over.
        // ponytail: one re-measure after a fixed wait, and exact() catches a place that does not fit whenever a layout pass shows it.
        main.postDelayed({ if (!closed) shown.keys.toList().forEach(::exact) }, Tuning.REFIT_SETTLE_MS)
    }

    // ---- views ------------------------------------------------------------------------------

    /**
     * Phase 13: the overlay's views are Material ones in the app's theme, always in its dark palette
     * (values-night): they sit over any app, light or dark, and look the same on both (README, "Phase 13").
     * Only the night bit is overridden, so the font size and the rest still follow the system.
     */
    private val look: Context = ContextThemeWrapper(
        service.createConfigurationContext(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES }), R.style.Theme_Freefall,
    )
    private fun c(id: Int) = look.getColor(id)

    private fun round(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radiusDp).toFloat(); stroke?.let { setStroke(dp(1), it) }
    }

    private fun panel(radiusDp: Int = Tuning.PANEL_RADIUS_DP) = round(c(R.color.surface), radiusDp, c(R.color.hairlineStrong))

    private fun text(size: Float, bold: Boolean = false, colour: Int = c(R.color.ink)) = TextView(look).apply {
        setTextColor(colour)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    /** A pill button: filled in the brand orange with dark text (white on orange is 3 to 1), or plain on the panel. */
    private fun button(label: String, filled: Boolean, onClick: () -> Unit) = MaterialButton(look).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, Tuning.TEXT_SP)
        insetTop = 0; insetBottom = 0
        cornerRadius = dp(Tuning.TOUCH_DP / 2)
        backgroundTintList = ColorStateList.valueOf(c(if (filled) R.color.canopy else R.color.hairlineStrong))
        setTextColor(c(if (filled) R.color.onCanopy else R.color.ink))
        // Nothing drawn outside the window (rule 5): no shadow.
        elevation = 0f; stateListAnimator = null
        minHeight = dp(Tuning.TOUCH_DP); minimumHeight = dp(Tuning.TOUCH_DP)
        minWidth = dp(Tuning.TOUCH_DP * 2); minimumWidth = dp(Tuning.TOUCH_DP * 2)
        setOnClickListener { onClick() }
    }

    /**
     * Allow counts once its panel has been whole for the settle time: a touch on its way to what was there before,
     * or on a panel that still fades in, is not a yes (rules 3 and 6). A panel that never shows is never allowed.
     * ponytail: the fade's length is added as a number. With the system's animations slowed down the fade ends later,
     * and Allow counts as soon as the panel is whole; count from the fade's end if that ever matters.
     */
    private fun settled(panel: View, shownAt: Long) = panel.alpha == 1f &&
        SystemClock.uptimeMillis() - shownAt >= Tuning.CONFIRM_SETTLE_MS + if (ValueAnimator.areAnimatorsEnabled()) Tuning.FADE_MS else 0

    private fun column(padded: Boolean = true) = LinearLayout(look).apply {
        orientation = LinearLayout.VERTICAL
        if (padded) { val p = dp(Tuning.PAD_DP + 4); setPadding(p, p, p, p); background = panel() }
    }

    /** Fades a window's view in; it goes at once. Not with the system's animations off, and never Stop or the bubble (rule 7). */
    private fun fadeIn(v: View) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        v.alpha = 0f
        // From the first frame that is out: a new window shows some 100 ms after its first draw, and a fade started
        // at once was over but for 50 ms before anything showed (measured, README "Device facts", phase 13).
        v.viewTreeObserver.registerFrameCommitCallback { v.animate().alpha(1f).setDuration(Tuning.FADE_MS).start() }
    }

    /** A scrolling view never taller than `maxHeight()`: what does not fit a turned display scrolls. */
    private inner class Scroller(private val maxHeight: () -> Int) : ScrollView(look) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val most = maxHeight().coerceAtLeast(dp(Tuning.TOUCH_DP))
            val h = View.MeasureSpec.getSize(heightMeasureSpec)
            val limit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) most else minOf(h, most)
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
        }
    }

    private fun spaced() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(Tuning.PAD_DP / 2) }

    // ---- start and end ------------------------------------------------------------------------

    /** Main thread: the ink layer, the bubble, and the ink worker. */
    fun start() {
        val ink = InkView(service)
        val lp = params(FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE).apply {
            width = WindowManager.LayoutParams.MATCH_PARENT; height = WindowManager.LayoutParams.MATCH_PARENT
        }
        try { addWindow(ink, lp); inkView = ink } catch (e: Exception) { Log.w(TAG, "no ink layer: marks are not drawn", e) }
        render()
        scope.launch { for (m in inks) draw(m) }
        scope.launch { recheck() }
        // Rule 11: listening under way ends when the screen goes off. Phase 12: the loop comes back on and after unlock.
        service.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }, Context.RECEIVER_NOT_EXPORTED)
        // Rule 13: a call closes the microphone at once.
        audio.addOnModeChangedListener(service.mainExecutor, modes)
        keepListening()
    }

    /** Main thread (onDestroy, or a test replacing this overlay): every window down, every pending task() cancelled. */
    fun close() {
        closed = true
        scope.cancel()
        pending.forEach { it.cancel() }
        main.removeCallbacksAndMessages(null)
        shown.keys.toList().forEach(::hide)
        inkView?.let { runCatching { wm.removeViewImmediate(it) } }
        inkView = null
        box = null; pill = null; question = null
        asking?.complete(false)
        publish()
        runCatching { service.unregisterReceiver(screen) }
        runCatching { audio.removeOnModeChangedListener(modes) }
        speaker?.close(); speaker = null
    }

    // ---- the bubble, and Stop in a window of its own -----------------------------------------

    /**
     * `info` is the bubble proper: a label (state, step, caption) and Freefall's drop, coloured by the state.
     * Phase 13: Stop is a window of its own, put up above the bubble, right sides lined up, when a task begins.
     * While it shows it moves only with a drag of the bubble and when the display turns, never when the label
     * changes, and the bubble stays where it is as Stop comes and goes (rule 7). Until phase 12 the two shared
     * one window, which moved as Stop came and went, and for some 50 ms the system still took touches at its
     * old place (README, "Device facts").
     */
    internal inner class Bubble {
        val root = LinearLayout(look)
        val info = LinearLayout(look)
        val label = column(padded = false)
        val title = text(Tuning.TEXT_SP, bold = true)
        val step = text(Tuning.SMALL_SP, colour = c(R.color.ink2))
        val caption = text(Tuning.SMALL_SP, colour = c(R.color.ink2)).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        val drop = DropView(look).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val stop = MaterialButton(look).apply {
            text = "Stop"
            contentDescription = "Stop the task"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Tuning.STOP_SP)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(STOP)
            insetTop = 0; insetBottom = 0
            cornerRadius = dp(Tuning.STOP_DP / 2)
            elevation = 0f; stateListAnimator = null // nothing drawn outside its window (rule 5)
            minHeight = dp(Tuning.STOP_DP); minimumHeight = dp(Tuning.STOP_DP)
            minWidth = dp(Tuning.TOUCH_DP * 2); minimumWidth = dp(Tuning.TOUCH_DP * 2)
            visibility = View.GONE
            setOnClickListener { stopNow() }
        }

        init {
            // Each as wide as its own words. A text that fills its parent keeps its last measure when new words fit
            // its old height, and the window was then sized for the words before (README, "Device facts", phase 13).
            val own = LinearLayout.LayoutParams.WRAP_CONTENT
            listOf(title, step, caption).forEach { it.maxWidth = dp(Tuning.BUBBLE_MAX_DP); label.addView(it, LinearLayout.LayoutParams(own, own)) }
            val p = dp(Tuning.PAD_DP)
            label.setPadding(p, p / 2, p, p / 2)
            label.background = panel(Tuning.LABEL_RADIUS_DP)
            label.minimumHeight = dp(Tuning.TOUCH_DP)
            label.gravity = Gravity.CENTER_VERTICAL
            info.orientation = LinearLayout.HORIZONTAL
            info.gravity = Gravity.CENTER_VERTICAL
            info.addView(label)
            info.addView(drop, LinearLayout.LayoutParams(dp(Tuning.DROP_DP), dp(Tuning.DROP_DP)))
            info.minimumWidth = dp(Tuning.TOUCH_DP); info.minimumHeight = dp(Tuning.TOUCH_DP)
            info.isClickable = true
            info.setOnClickListener { openBox() }  // nothing while Stop shows; while the box is open the bubble is away
            // The long-click action (TalkBack, Switch Access) listens until the end of speech. A real touch never
            // gets here: Drag takes every touch, and a held one listens until it is let go.
            info.setOnLongClickListener { listen(held = false); true }
            info.setOnTouchListener(Drag())
            root.addView(info)
        }
    }

    internal val bubble by lazy { Bubble() }
    /** main. False hides the bubble (tests of earlier phases); Stop still shows while a task runs. */
    private var bubbleOn = true
    /** main. Tasks running now, each with its claim on Stop. */
    private var claims = 0
    /** Stop shows now (any thread). */
    @Volatile var stopShowing = false; private set
    /** main. Where the bubble was when it was last taken down. */
    private var lastAt: Point? = null

    /** Main thread. Shows or hides the bubble. */
    fun showBubble(on: Boolean) {
        bubbleOn = on
        if (!on) closeBox()
        render()
    }

    /** Main thread: the windows as the state, the claims and [bubbleOn] want them. Throws nothing. */
    private fun render() {
        val b = bubble
        b.title.text = if (hearing) "Listening" else if (loopOpen) "${state.name} · listening" else state.name
        // With no task running, the step line names the mode a spoken task will use (display only: [step] stays null).
        // It stays while the user holds the bubble to speak: that is when it matters, and the bubble keeps its size.
        val shownStep = step ?: if (state in IDLE) "Spoken tasks: ${Settings(service).mode.let { if (it == Mode.DryRun) "Dry-run" else it.name }}" else null
        b.step.text = shownStep.orEmpty(); b.step.visibility = if (shownStep.isNullOrEmpty()) View.GONE else View.VISIBLE
        b.caption.text = caption.orEmpty(); b.caption.visibility = if (caption.isNullOrEmpty()) View.GONE else View.VISIBLE
        // An error is shown whole: it is what the user reads out when a task did not start. So is what a task says at its end.
        b.caption.maxLines = if (state == State.Error || state == State.Done) 8 else 3
        b.info.contentDescription = listOfNotNull("Freefall: ${b.title.text}", shownStep, caption, "Tap to give a task, hold to talk").joinToString(". ")
        dropLook()
        val stop = claims > 0
        b.stop.visibility = if (stop) View.VISIBLE else View.GONE
        stopShowing = stop
        if (stop) dropBox() // nothing of ours covers Stop
        val d = display()
        val s = shown[b.root]
        // The bubble makes way for the task box, whose head carries the drop and the name meanwhile: the box is on
        // top, and on a phone it reaches down to the bubble and cut through its label (review of phase 13).
        if (!bubbleOn || box != null) {
            // From the right edge it comes back at the right edge, whatever its label is by then.
            // ponytail: its top is kept in pixels: when the display turns meanwhile, it is only kept on the screen.
            if (s != null) { lastAt = Point(if (atRight(s)) Int.MAX_VALUE else s.lp.x, s.lp.y); hide(b.root) }
        } else if (s == null) {
            val at = lastAt
            size(b.root, params(0))
            try {
                show(b.root, at?.x ?: d.width(), at?.y ?: (d.height() / 2 - b.root.measuredHeight / 2), FLAG_NOT_FOCUSABLE)
            } catch (e: Exception) {
                Log.w(TAG, "the bubble cannot be shown", e)
            }
        } else {
            // At the right edge it stays there as it grows or shrinks; its top stays where it is, under Stop.
            // ponytail: near the bottom edge a taller label still pushes the bubble up, and its top goes under Stop
            // (Stop's window came later and stays above it, whole). Cut the label there if that is ever in the way.
            move(b.root, if (atRight(s)) d.width() else s.lp.x, s.lp.y)
        }
        if (!stop) hide(b.stop)
        else if (shown[b.stop] == null) try { showStop() } catch (e: Exception) { Log.w(TAG, "Stop cannot be shown", e) }
    }

    private fun atRight(s: Shown) = s.lp.x + s.lp.width + offset(s).x >= display().width() - 1

    /** Puts Stop up above the bubble, in its place from the first frame (it never fades or slides: rule 7). */
    private fun showStop() {
        val b = bubble
        size(b.stop, params(0))
        roomForStop()
        stopAt().let { show(b.stop, it.x, it.y, FLAG_NOT_FOCUSABLE) }
    }

    /** A bubble too near the top for Stop above it goes down first: only then does Stop come, or move. */
    private fun roomForStop() {
        val s = shown[bubble.root] ?: return
        val need = bubble.stop.measuredHeight + dp(Tuning.STOP_GAP_DP)
        if (s.lp.y < need) move(bubble.root, if (atRight(s)) display().width() else s.lp.x, need)
    }

    /** Stop's place: right above the bubble, their right sides lined up; at the right edge, mid height, while the bubble is not up. */
    private fun stopAt(): Point {
        val d = display(); val st = bubble.stop
        val s = shown[bubble.root] ?: return Point(d.width(), d.height() / 2 - st.measuredHeight / 2)
        val y = s.lp.y - dp(Tuning.STOP_GAP_DP) - st.measuredHeight
        return Point(if (atRight(s)) d.width() else s.lp.x + s.lp.width - st.measuredWidth, y)
    }

    /**
     * Phase 13: the drop's colour, glyph and ring (README, "Phase 13", the colour of each state). A ring turns only
     * while a task runs: with Keep listening on, the ring stands still, and nothing moves without end.
     */
    private fun dropLook() {
        val waiting = pill != null || question != null
        fun soft(id: Int) = c(id) and 0x00FFFFFF or (0xD9 shl 24) // the colour at 0.85, as upstream's first stop
        val stops = when {
            hearing -> intArrayOf(soft(R.color.sky), c(R.color.sky), c(R.color.sky))
            state == State.Error -> intArrayOf(soft(R.color.cutaway), c(R.color.cutaway), c(R.color.cutaway))
            waiting || state == State.Paused -> intArrayOf(soft(R.color.hold), c(R.color.hold), c(R.color.holdDeep))
            state == State.Done -> intArrayOf(soft(R.color.landed), c(R.color.landed), c(R.color.landed))
            else -> intArrayOf(c(R.color.canopyHi), c(R.color.canopy), c(R.color.canopyDeep))
        }
        val glyph = when {
            hearing -> DropView.Glyph.None
            state == State.Error -> DropView.Glyph.Alert
            waiting || state == State.Paused -> DropView.Glyph.Pause
            state == State.Done -> DropView.Glyph.Check
            else -> DropView.Glyph.None
        }
        val running = state == State.Thinking || state == State.Working
        val ring = when { hearing -> c(R.color.sky); running && !waiting -> c(R.color.canopy); loopOpen -> c(R.color.sky); else -> null }
        bubble.drop.show(stops, glyph, c(R.color.onCanopy), ring, spin = running && !waiting && !hearing)
    }

    /**
     * Drags the bubble's window, and Stop's with it; a touch that does not move is a click, and one held still
     * for [Tuning.HOLD_MS] talks (Phase 8): listening until it is let go.
     */
    private inner class Drag : View.OnTouchListener {
        private val slop = ViewConfiguration.get(service).scaledTouchSlop
        private var x0 = 0f; private var y0 = 0f; private var lx = 0; private var ly = 0; private var dragging = false
        private var long = false
        private val hold = Runnable { long = true; listen(held = true) }
        override fun onTouch(view: View, e: MotionEvent): Boolean {
            val s = shown[bubble.root] ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; lx = s.lp.x; ly = s.lp.y; dragging = false; long = false
                    // Never sooner than the user's own "touch and hold delay" (Android's accessibility settings).
                    main.postDelayed(hold, maxOf(Tuning.HOLD_MS, ViewConfiguration.getLongPressTimeout().toLong()))
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - x0; val dy = e.rawY - y0
                    if (!dragging && !long && dx * dx + dy * dy > slop * slop) { dragging = true; main.removeCallbacks(hold) }
                    if (dragging) {
                        val st = shown[bubble.stop]
                        // With Stop up, the bubble stays low enough for Stop to fit above it.
                        val top = st?.let { it.lp.height + dp(Tuning.STOP_GAP_DP) } ?: 0
                        move(bubble.root, lx + dx.roundToInt(), maxOf(ly + dy.roundToInt(), top))
                        if (st != null) stopAt().let { move(bubble.stop, it.x, it.y) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold)
                    if (long) letGo?.complete(Unit) else if (!dragging && e.actionMasked == MotionEvent.ACTION_UP) view.performClick()
                }
            }
            return true
        }
    }

    // ---- voice (Phase 8) ----------------------------------------------------------------------

    /** Speech to text; tests hand in a fake. main */
    internal var recogniser: Recogniser = AndroidRecogniser(service)
    /** Speaks `say` lines while the user has Speak replies on; made at the first one. Tests hand in a fake. main */
    internal var speaker: Speaker? = null
    /** The microphone is allowed. Tests replace it: taking the permission away ends the app's process, the test's too. */
    internal var micAllowed: () -> Boolean = { service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    /** The recogniser is open now. main */
    internal var hearing = false; private set
    /** Completed when the user lets go of a hold. main */
    private var letGo: CompletableDeferred<Unit>? = null
    @Volatile private var listening: Job? = null

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) { listening?.cancel(); session?.cancel() }
            wake.trySend(Unit)
        }
    }

    /**
     * Main thread: opens the recogniser for a hold (`held`: until [letGo] completes) or for the long-click
     * action (until the end of speech). What is heard is shown, then goes to the running task, or else
     * starts one with the stored defaults, as the box's Go does. False when nothing listens.
     */
    internal fun listen(held: Boolean): Boolean {
        if (closed || hearing) return false
        // Speech answers no question (rules 6 and 3), and the box is for typing: while one is up a hold does nothing.
        if (pill != null || question != null || box != null) return false
        speaker?.silence()
        // Rule 11: never while the phone is locked or the screen is off. Rule 13: nor while a call is on.
        if (!service.screenUsable() || callOn()) return false
        val off = when {
            !recogniser.available() -> AndroidRecogniser.NO_RECOGNISER
            !micAllowed() -> AndroidRecogniser.NO_MIC
            else -> null
        }
        if (off != null) { caption = off; render(); return false }
        val enough = CompletableDeferred<Unit>()
        if (held) letGo = enough
        hearing = true
        caption = null
        render()
        val ear = recogniser
        // The hold takes the microphone from the listening loop, which waits until [hearing] is over (Phase 12).
        val loopEar = session?.also { it.cancel() }
        listening = scope.launch {
            val text = try {
                loopEar?.join()
                ear.listen(enough).trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui { caption = (e as? VoiceOff)?.message ?: "Listening failed."; render() }
                null
            } finally {
                ui { hearing = false; if (letGo === enough) letGo = null; render(); wake.trySend(Unit) }
            }
            if (text == null) return@launch
            ui { caption = text.ifEmpty { NOTHING_HEARD }; render() }
            if (text.isEmpty()) return@launch
            // Phase 12: the hold addresses Freefall. Idle, a task; working, a stop phrase stops, anything else steers.
            // Nothing goes to a busy brain: phase 8 sent the text to the running task, which the brain refused unless it was a stop.
            val working = withContext(Dispatchers.Main) { claims > 0 || pill != null }
            val r = route(text, working, Settings(service).words, held = true, isStop = stopPhrase)
            withContext(Dispatchers.Main) { act(r) }
        }
        return true
    }

    /**
     * Upstream's stop phrases. [route] asks only about a sentence said to Freefall (rule 12), idle too: idle, a stop
     * phrase is no task ("freefall, cancel" would else start a task named "cancel").
     */
    private val stopPhrase: (String) -> Boolean = { t -> runCatching { service.isStop(t) }.getOrDefault(false) }

    /** Main thread: what a sentence said to Freefall does ([route]). Stop: the user's Stop. Steer: Stop, then the new task. */
    private fun act(r: Heard) {
        when (r) {
            is Heard.Task -> { caption = r.text; render(); Settings(service).let { give(r.text, it.mode, it.thisApp, spoken = true) } }
            is Heard.Steer -> {
                caption = r.text; render()
                stopNow() // the pill and the consent question answer no
                val j = scope.launch {
                    val (parts, mode, thisApp) = service.steer(r.text) ?: return@launch
                    withContext(Dispatchers.Main) { give(steered(parts), mode, thisApp, spoken = true, parts = parts) }
                }
                pending += j // a Stop meanwhile drops the steer
                j.invokeOnCompletion { pending -= j }
            }
            Heard.Stop -> stopNow()
            Heard.Ask -> { caption = SAY_WHAT; render() }
            Heard.Other, Heard.Drop -> {}
        }
    }

    // ---- keep listening (Phase 12) ------------------------------------------------------------

    private val audio = service.getSystemService(AudioManager::class.java)
    /** A call is on: any audio mode but MODE_NORMAL (rule 13). Tests replace it, as [micAllowed]. */
    internal var callOn: () -> Boolean = { audio.mode != AudioManager.MODE_NORMAL }
    private val modes = AudioManager.OnModeChangedListener { modeChanged() }
    /** Wakes the loop: the switch, the screen, a call, the box or the question closing, a hold ending. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** The loop, while Keep listening is on. main */
    private var loop: Job? = null
    /** The loop's open recogniser session: a hold, the box, the question, the screen going off and a call close it. main */
    private var session: Job? = null
    /** The microphone is open for the loop. main */
    internal var loopOpen = false; private set
    /**
     * MainActivity's "Try your words", set while its screen shows: what the loop hears is shown there and starts
     * nothing; a stop still stops (rule 7). The one place overheard speech is shown. main
     */
    internal var tryWords: ((String) -> Unit)? = null
    /** The last sentence not said to Freefall, and when: "the sentence before" a lone work word. Memory only (rule 12). main */
    private var before: Pair<String, Long>? = null

    /** The audio mode changed (a call came or went): a call closes the microphone, the loop's and a hold's (rule 13). Tests call it after changing [callOn]. */
    internal fun modeChanged() = ui { if (callOn()) { listening?.cancel(); session?.cancel() }; wake.trySend(Unit) }

    /** Starts or ends the loop as the stored switch and the stored yes say (any thread). */
    fun keepListening() = ui {
        val s = Settings(service)
        if (s.alwaysListen && s.listenAccepted) { if (loop == null) loop = scope.launch(Dispatchers.Main) { listenLoop() } }
        else { loop?.cancel(); loop = null; before = null }
        wake.trySend(Unit)
    }

    /** main: the microphone may open for the loop now (rules 11 and 13; the box is for typing, the question for touch). */
    private fun mayListen() = !closed && !hearing && box == null && question == null &&
        service.screenUsable() && !callOn() && micAllowed() && recogniser.available()

    /**
     * Main thread. One on-device session after another while [mayListen]. ponytail: words said between two sessions are
     * lost; upgrade: one long session with RecognizerIntent.EXTRA_SEGMENTED_SESSION if the phone's recogniser has it.
     */
    private suspend fun listenLoop() {
        var errors = 0
        try {
            while (true) {
                if (!mayListen()) {
                    if (loopOpen) { loopOpen = false; render() }
                    // ponytail: a fixed look again besides the wakes, for what sends none (the microphone allowed, a recogniser installed).
                    withTimeoutOrNull(Tuning.LOOP_CHECK_MS) { wake.receive() }
                    continue
                }
                val t0 = SystemClock.elapsedRealtime()
                val ear = recogniser
                val j = scope.async(Dispatchers.Main) { ear.listen(CompletableDeferred()) }
                session = j
                if (!loopOpen) { loopOpen = true; render() }
                val text = try {
                    j.await().trim()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive() // the switch went off; else the session alone was closed
                    continue
                } catch (e: Exception) {
                    val off = e as? VoiceOff
                    if (off?.retry != true && (++errors >= Tuning.LISTEN_ERRORS_MAX || off?.message in FATAL)) {
                        Settings(service).alwaysListen = false
                        loop = null
                        caption = off?.message ?: "Keep listening is off: listening failed $errors times in a row."
                        return
                    }
                    delay(Tuning.LISTEN_RETRY_MS)
                    continue
                } finally {
                    j.cancel()
                    withContext(NonCancellable) { j.join() } // the microphone is closed before anything opens it again
                    if (session === j) session = null
                }
                errors = 0
                if (SystemClock.elapsedRealtime() - t0 < Tuning.LISTEN_MIN_SESSION_MS) delay(Tuning.LISTEN_RETRY_MS)
                if (text.isNotEmpty()) heard(text, t0)
            }
        } finally {
            loopOpen = false
            render()
        }
    }

    /** Main thread: a sentence from the loop, its session opened at `t0`. Overheard speech is not shown or logged (rule 12). */
    private suspend fun heard(text: String, t0: Long) {
        val now = SystemClock.elapsedRealtime()
        // Said while Freefall spoke, or just after: it may be its own voice, so only a stop counts.
        val guarded = (speaker?.lastSpoke() ?: 0L).let { it > 0 && it + Tuning.SPEAK_GUARD_MS > t0 }
        val working = claims > 0 || pill != null
        val b = before?.takeIf { now - it.second <= Tuning.BEFORE_WORD_MS }?.first
        val words = Settings(service).words
        val r = withContext(Dispatchers.Default) { route(text, working, words, guarded = guarded, before = b, isStop = stopPhrase) }
        if (r == Heard.Other) { if (!guarded) before = text to now } else if (r != Heard.Drop) before = null
        tryWords?.let { it(tried(text, r)); if (r != Heard.Stop) return } // rule 7: a stop acts there too
        act(r)
    }

    // ---- Stop (rule 7) ------------------------------------------------------------------------

    /**
     * One task's claim on Stop, taken by [FreefallService.task] whoever gave the task. Stop shows
     * while any claim is held. Returns the claim's release (any thread, once or more), or null when
     * Stop cannot be shown. A new task also clears the last one's error.
     */
    suspend fun claimStop(): (() -> Unit)? =
        // In two steps: withContext(NonCancellable + Dispatchers.Main) alone would still drop the result of a
        // caller cancelled meanwhile, and the claim it took could never be released.
        withContext(NonCancellable) { claimOnMain() }

    private suspend fun claimOnMain(): (() -> Unit)? = withContext(Dispatchers.Main) {
        if (closed) return@withContext null
        stopPressed = false // a new task: the last one's Stop is not this one's
        answered = false
        claims++
        if (failed || state == State.Done) { failed = false; state = State.Thinking; caption = null }
        render()
        if (shown[bubble.stop] == null) {
            claims--
            render()
            return@withContext null
        }
        val once = AtomicBoolean()
        val release: () -> Unit = { if (once.compareAndSet(false, true)) ui { claims--; render() } }
        release
    }

    /** The user's Stop (the button, or Volume Down twice): a task still being set up is cancelled, then the session stops. */
    fun stopNow() {
        // The consent question first: task() holds the service's lock while it is open, so stop()
        // would wait for it. No is the answer, at once (rule 7).
        stopPressed = true
        asking?.complete(false)
        // Phase 12: and the pill, at once, whoever asked (the session also cancels its question, rule 6).
        if (Looper.myLooper() == Looper.getMainLooper()) pill?.answer?.complete(false) else ui { pill?.answer?.complete(false) }
        listening?.cancel() // the microphone closes (Phase 8)
        speaker?.silence()
        pending.forEach { it.cancel() }
        scope.launch { service.stop() }
    }

    /** Stop was pressed since the latest task claimed it: a consent question still to come is no. */
    @Volatile private var stopPressed = false

    // ---- the task box -------------------------------------------------------------------------

    internal class Box(val root: View, val text: EditText, val modes: Map<Mode, CompoundButton>, val whole: CompoundButton, val thisApp: CompoundButton, val go: Button, val listen: CompoundButton?)
    /** main */
    internal var box: Box? = null; private set

    /** Main thread. The task box: rule 1, Dry-run and Whole phone until the user picks; Go remembers the pick. */
    internal fun openBox() {
        // The box would cover Stop, and a task is running anyway.
        if (box != null || closed || claims > 0) return
        val settings = Settings(service)
        val content = column()
        // On a turned display the box is taller than the screen: it scrolls.
        val root = Scroller { display().height() - insets().y }.apply { background = panel(); addView(content) }
        val head = LinearLayout(look).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(DropView(look).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                show(intArrayOf(c(R.color.canopyHi), c(R.color.canopy), c(R.color.canopyDeep)), DropView.Glyph.None, 0, null, false)
            }, LinearLayout.LayoutParams(dp(Tuning.PAD_DP * 2), dp(Tuning.PAD_DP * 2)))
            addView(text(Tuning.TEXT_SP, bold = true).apply { text = "Freefall" },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Tuning.PAD_DP / 2) })
        }
        val edit = EditText(look).apply {
            hint = "What should Freefall do?"
            contentDescription = "Task"
            setTextColor(c(R.color.ink)); setHintTextColor(c(R.color.ink2))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Tuning.TEXT_SP)
            background = round(c(R.color.surfaceSunken), Tuning.FIELD_RADIUS_DP, c(R.color.hairlineStrong))
            val p = dp(Tuning.PAD_DP); setPadding(p, p, p, p)
            isSingleLine = true // before minHeight: it sets one line as the least height
            // The keyboard's own key gives the task, as Go does: the keyboard can cover Go (below).
            imeOptions = EditorInfo.IME_ACTION_GO
            minHeight = dp(Tuning.TOUCH_DP)
            minWidth = dp(Tuning.BOX_DP)
        }
        /** A chip that says whether it is chosen (Material's filter chip, checkable). */
        fun chip(label: String, said: String = label) = Chip(look).apply {
            text = label; contentDescription = said; isCheckable = true; id = View.generateViewId()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Tuning.SMALL_SP)
            setEnsureMinTouchTargetSize(true)
        }
        fun chips(said: String, vararg all: Chip) = ChipGroup(look).apply {
            contentDescription = said; isSingleSelection = true; isSelectionRequired = true
            chipSpacingHorizontal = dp(Tuning.PAD_DP / 2); chipSpacingVertical = 0
            all.forEach(::addView)
        }
        val lines = linkedMapOf(
            Mode.DryRun to "Dry-run: shows the steps, does nothing",
            Mode.Guide to "Guide: points, does nothing",
            Mode.Background to "Background: acts inside this app",
            Mode.Drive to "Drive: touches the screen",
        )
        val modes = lines.mapValues { (_, line) -> chip(line.substringBefore(':'), line) }
        // The chosen mode's line, under the chips.
        val modeLine = text(Tuning.SMALL_SP, colour = c(R.color.ink2)).apply { maxWidth = dp(Tuning.BOX_DP) }
        val modeGroup = chips("Mode", *modes.values.toTypedArray())
        val whole = chip("Whole phone")
        val thisApp = chip("This app")
        val scopeGroup = chips("Scope", whole, thisApp)
        modes.forEach { (mode, chip) -> chip.setOnCheckedChangeListener { _, on -> if (on) modeLine.text = lines.getValue(mode) } }
        // Background acts only inside one app.
        modes.getValue(Mode.Background).setOnCheckedChangeListener { _, on ->
            if (on) { thisApp.isChecked = true; modeLine.text = lines.getValue(Mode.Background) }
            whole.isEnabled = !on; whole.alpha = if (on) 0.4f else 1f
        }
        // Rule 1: Dry-run and Whole phone, unless the user picked otherwise here or in the app's settings.
        (if (settings.thisApp) thisApp else whole).isChecked = true
        modes.getValue(settings.mode).isChecked = true
        lateinit var b: Box
        val go = button("Go", filled = true) { go(b) }.apply { contentDescription = "Give the task" }
        // Phase 12: the quick "Keep listening" switch, once the user said yes to its text in the app.
        val listen = if (!settings.listenAccepted) null else MaterialSwitch(look).apply {
            text = "Keep listening"; setTextColor(c(R.color.ink)); setTextSize(TypedValue.COMPLEX_UNIT_SP, Tuning.TEXT_SP)
            minHeight = dp(Tuning.TOUCH_DP); isChecked = settings.alwaysListen
            setOnCheckedChangeListener { _, on -> Settings(service).alwaysListen = on; keepListening() }
        }
        b = Box(root, edit, modes, whole, thisApp, go, listen)
        edit.setOnEditorActionListener { _, _, _ -> go(b); true } // the keyboard's key, and Enter on a real keyboard
        val buttons = LinearLayout(look).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            addView(button("Close", filled = false) { closeBox() }.apply { contentDescription = "Close the task box" })
            addView(go, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Tuning.PAD_DP) })
        }
        content.background = null
        content.addView(head)
        content.addView(edit, spaced().apply { width = LinearLayout.LayoutParams.MATCH_PARENT; topMargin = dp(Tuning.PAD_DP) })
        content.addView(modeGroup, spaced())
        content.addView(modeLine)
        content.addView(scopeGroup, spaced())
        listen?.let { content.addView(it, spaced()) }
        content.addView(buttons, spaced().apply { width = LinearLayout.LayoutParams.MATCH_PARENT; topMargin = dp(Tuning.PAD_DP) })
        val d = display()
        try {
            // Focusable: it takes the keyboard while it is open, and only then. At the top, under the status bar:
            // the keyboard takes the lower part of the screen, and on a phone-sized display (360 x 800 dp) the box
            // with the Keep listening row ends 35 dp above it (review of phase 13).
            // ponytail: a box that reaches under the keyboard (large text, a taller keyboard) is not made smaller:
            // the keyboard's own key gives the task, and closing the keyboard shows the rest. Upgrade: a box that
            // scrolls in the room above the keyboard.
            show(root, d.width(), underBar() + dp(Tuning.PAD_DP), 0, WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            fadeIn(root)
            session?.cancel() // the box is for typing: the loop's microphone closes (Phase 12)
            // Back closes the box. A window of a service gets Back only through this callback (README, "Device facts").
            root.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { closeBox() }
            box = b
            render() // the bubble makes way
            edit.requestFocus()
            // The keyboard is asked for once the window has the focus: asked before, it is ignored ("not served").
            // The system sometimes drops that request (PHASE_SERVER_UPDATE_CLIENT_VISIBILITY) while the window
            // still counts it as made, and then even a tap on the field brings no keyboard: so while the
            // keyboard is not up, it is hidden and asked for again (README, Device facts).
            fun ask(n: Int) {
                if (box?.text !== edit || !edit.hasWindowFocus() || !edit.hasFocus()) return
                if (service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) return
                val c = edit.windowInsetsController ?: return
                if (n > 0) c.hide(WindowInsets.Type.ime())
                c.show(WindowInsets.Type.ime())
                if (n + 1 < Tuning.KEYBOARD_TRIES) main.postDelayed({ ask(n + 1) }, Tuning.KEYBOARD_RETRY_MS)
            }
            edit.viewTreeObserver.addOnWindowFocusChangeListener { has -> if (has) ask(0) }
        } catch (e: Exception) {
            Log.w(TAG, "the task box cannot be shown", e)
        }
    }

    /** Main thread. Closes the task box; the bubble comes back. */
    internal fun closeBox() { if (dropBox()) render() }

    /** Takes the task box down; true when there was one. The bubble comes back with the next [render]. */
    private fun dropBox(): Boolean {
        val b = box ?: return false
        box = null
        service.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(b.text.windowToken, 0)
        hide(b.root)
        wake.trySend(Unit)
        return true
    }

    private fun go(b: Box) {
        val text = b.text.text.toString().trim()
        if (text.isEmpty()) return
        val mode = b.modes.entries.first { it.value.isChecked }.key
        val thisApp = b.thisApp.isChecked
        closeBox()
        // The pick is remembered (rule 1): the next box and every spoken task start from it.
        // Background forces This app, so it is not taken as the user's pick of scope.
        Settings(service).let { it.mode = mode; if (mode != Mode.Background) it.thisApp = thisApp }
        // A typed task starts with an empty caption: a line left by the last hold or reply is not about it.
        caption = null
        render()
        give(text, mode, thisApp)
    }

    /**
     * Gives a task off the main thread, once the box and the keyboard are down. A refusal (no
     * consent, no Stop, no app in front) shows as an error.
     */
    internal fun give(text: String, mode: Mode, thisApp: Boolean, spoken: Boolean = false, parts: List<String> = listOf(text)): Job {
        val j = scope.launch {
            try {
                withTimeoutOrNull(Tuning.KEYBOARD_GONE_MS) {
                    while (service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) delay(50)
                }
                // Drive touches the screen for the user: only with their consent, given in the app.
                if (mode == Mode.Drive && !service.driveConsent) throw IllegalStateException(DRIVE_OFF)
                // Background acts only inside one app, whoever asks.
                service.task(text, mode, thisApp || mode == Mode.Background, service.driveConsent, spoken, parts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error("refused", e.message ?: e.toString())
            }
        }
        pending += j
        j.invokeOnCompletion { pending -= j }
        return j
    }

    // ---- the confirmation pill (rule 6) -------------------------------------------------------

    internal class Pill(val root: View, val allow: Button, val cancel: Button, val tick: Runnable, val answer: CompletableDeferred<Boolean>)
    /** main */
    internal var pill: Pill? = null; private set
    private val pillTurn = Mutex()

    /**
     * Throws when the pill cannot be shown: that is no. The session cancels this call when its time
     * is up or on Stop, and the pill comes down in `finally`. One pill at a time.
     */
    override suspend fun confirm(summary: String, countdownS: Double): Boolean = pillTurn.withLock {
        val answer = CompletableDeferred<Boolean>()
        var p: Pill? = null
        try {
            withContext(Dispatchers.Main) { p = openPill(summary, countdownS, answer) }
            answer.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { p?.let(::closePill) }
        }
    }

    private fun openPill(summary: String, countdownS: Double, answer: CompletableDeferred<Boolean>): Pill {
        check(!closed) { "the overlay is closed" }
        val root = column().apply { background = panel(Tuning.LABEL_RADIUS_DP) }
        val what = text(Tuning.TEXT_SP, bold = true).apply { text = summary; maxWidth = dp(Tuning.BOX_DP - Tuning.RING_DP - Tuning.PAD_DP); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val left = text(Tuning.SMALL_SP, colour = c(R.color.ink2))
        val ring = CountdownView(look, c(R.color.hairlineStrong), c(R.color.hold), c(R.color.ink), sp(Tuning.SMALL_SP))
        val shownAt = SystemClock.uptimeMillis()
        val total = (countdownS * 1000).toLong()
        val end = shownAt + total
        // An Allow in the pill's first moment is not counted: it may be a touch meant for what was there before.
        val allow = button("Allow", filled = true) { if (settled(root, shownAt)) answer.complete(true) }
            .apply { contentDescription = "Allow: $summary" }
        val cancel = button("Cancel", filled = false) { answer.complete(false) }.apply { contentDescription = "Cancel: $summary" }
        val top = LinearLayout(look).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ring, LinearLayout.LayoutParams(dp(Tuning.RING_DP), dp(Tuning.RING_DP)))
            addView(LinearLayout(look).apply { orientation = LinearLayout.VERTICAL; addView(what); addView(left) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Tuning.PAD_DP) })
        }
        val row = LinearLayout(look).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            addView(cancel)
            addView(allow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Tuning.PAD_DP) })
        }
        root.addView(top); root.addView(row, spaced().apply { width = LinearLayout.LayoutParams.MATCH_PARENT; topMargin = dp(Tuning.PAD_DP) })
        val tick = object : Runnable {
            override fun run() {
                val ms = end - SystemClock.uptimeMillis()
                val s = ceil(ms / 1000.0).toInt().coerceAtLeast(0)
                left.text = "$s s to answer"
                ring.show(if (total > 0) ms.toFloat() / total else 0f, s) // the same end, the same count
                if (ms <= 0) answer.complete(false) else main.postDelayed(this, Tuning.COUNTDOWN_TICK_MS)
            }
        }
        tick.run()
        val p = Pill(root, allow, cancel, tick, answer)
        try {
            size(root, params(0))
            pillAt(root).let { show(root, it.x, it.y, FLAG_NOT_FOCUSABLE) }
        } catch (e: Exception) {
            main.removeCallbacks(tick)
            throw e
        }
        fadeIn(root)
        pill = p
        dropLook()
        return p
    }

    /**
     * Where the pill goes: top, or bottom when the bubble or Stop is at the top, so the pill never covers Stop. In
     * screen pixels: a new window can land lower than asked (README, "Device facts"), which the top place allows for.
     */
    // ponytail: two places; a bubble in the middle of a low (turned) display can meet both. Place by free space if it grows.
    private fun pillAt(root: View): Point {
        val d = display()
        val top = d.height() / 10
        val bub = ours()
        val covers = bub != null && bub.top < top + root.measuredHeight + insets().y && bub.bottom > top
        return Point((d.width() - root.measuredWidth) / 2, if (covers) d.height() - top - root.measuredHeight else top)
    }

    /** The bubble's and Stop's rectangles together, as far as they are up. */
    private fun ours(): Rect? = listOfNotNull(shown[bubble.root]?.rect, shown[bubble.stop]?.rect)
        .reduceOrNull { a, b -> Rect(a).apply { union(b) } }

    private fun closePill(p: Pill) {
        main.removeCallbacks(p.tick)
        hide(p.root)
        if (pill === p) pill = null
        dropLook()
    }

    // ---- the consent question (rule 3, Phase 7) -----------------------------------------------

    internal class Question(val root: View, val names: TextView, val allow: Button, val cancel: Button)
    /** main */
    internal var question: Question? = null; private set
    /** The open question's answer (any thread): Stop answers it no. */
    @Volatile private var asking: CompletableDeferred<Boolean>? = null
    private val questionTurn = Mutex()
    /** How long the question waits for an answer; [Tuning.CONSENT_WAIT_MS] (tests shorten it). */
    @Volatile internal var consentWaitMs = Tuning.CONSENT_WAIT_MS

    /**
     * Asks before the first frame goes to companies the user has not allowed yet. No answer within
     * [Tuning.CONSENT_WAIT_MS], Cancel, Back and Stop are no; so is a question that cannot be shown
     * (it throws). Called inside [FreefallService.task], which holds the service's lock meanwhile:
     * nothing here calls task() or stop().
     */
    suspend fun askConsent(all: List<String>, new: List<String>): Boolean = questionTurn.withLock {
        val answer = CompletableDeferred<Boolean>()
        asking = answer
        var q: Question? = null
        try {
            if (stopPressed) return@withLock false
            withContext(Dispatchers.Main) { q = openQuestion(all, new, answer) }
            withTimeoutOrNull(consentWaitMs) { answer.await() } ?: false
        } finally {
            asking = null
            withContext(NonCancellable + Dispatchers.Main) { q?.let(::closeQuestion) }
        }
    }

    private fun openQuestion(all: List<String>, new: List<String>, answer: CompletableDeferred<Boolean>): Question {
        check(!closed) { "the overlay is closed" }
        val root = column()
        val body = column(padded = false)
        fun line(size: Float, bold: Boolean = false, words: String, colour: Int = c(R.color.ink)) = text(size, bold, colour).apply { text = words; maxWidth = dp(Tuning.BOX_DP) }
        body.addView(line(Tuning.TEXT_SP + 2, true, "Allow Freefall to send your screen?"))
        val names = line(Tuning.TEXT_SP, words = if (all.isEmpty()) "To no company: this model runs on the phone."
            else all.joinToString("\n") { "• $it" + if (it in new) "  (new)" else "" })
        body.addView(names, spaced().apply { topMargin = dp(Tuning.PAD_DP) })
        body.addView(line(Tuning.SMALL_SP, colour = c(R.color.ink2), words = "While a task runs, Freefall sends pictures of the screen and the text of apps to " +
            (if (all.size == 1) "this company" else "these companies") + ", so that its model can choose the next step. " +
            "Nothing is sent before you allow it. Password fields are blacked out."), spaced().apply { topMargin = dp(Tuning.PAD_DP) })
        // An Allow in the question's first moment is not counted, as on the pill: the question opens a moment
        // after the user's tap on Go, and a second tap landing here must not be the yes of rule 3.
        val shownAt = SystemClock.uptimeMillis()
        val allow = button("Allow", filled = true) { if (settled(root, shownAt)) answer.complete(true) }
            .apply { contentDescription = "Allow sending the screen" }
        val cancel = button("Cancel", filled = false) { answer.complete(false) }.apply { contentDescription = "Do not send the screen" }
        val row = LinearLayout(look).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            addView(cancel)
            addView(allow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Tuning.PAD_DP) })
        }
        // The words scroll when the room is low (a turned display); the buttons always show.
        // The row gets its own height outright and the scroller the weight, so when the window is short the
        // scroller shrinks; measured in turn, the row came after the words and was left 0 high.
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val rowH = row.measuredHeight
        val gap = dp(Tuning.PAD_DP)
        root.addView(Scroller { questionRoom().height() - rowH - gap - root.paddingTop - root.paddingBottom }.apply { addView(body) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH).apply { topMargin = gap })
        val q = Question(root, names, allow, cancel)
        val room = questionRoom()
        size(root, params(0), room)
        // Focusable, so Back comes to it (README, "Device facts"); Back is Cancel.
        show(root, questionX(root, room), questionY(root, room), 0, room = room)
        session?.cancel() // answered by touch only (rule 13): the loop's microphone closes
        root.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { answer.complete(false) }
        fadeIn(root)
        question = q
        dropLook()
        return q
    }

    /**
     * Where the question may go, in screen pixels: the largest part of the screen beside or above or
     * below the bubble and Stop that is wide enough, so it never covers Stop.
     * ponytail: placed when it opens and when the display turns; a bubble dragged under it meanwhile is covered.
     */
    private fun questionRoom(): Rect {
        val d = display(); val ins = insets(); val m = dp(Tuning.PAD_DP)
        val all = Rect(ins.x, ins.y, d.width(), d.height())
        val bub = ours() ?: return all
        val wide = minOf(dp(Tuning.BOX_DP) + 2 * m, all.width())
        return listOf(
            Rect(all.left, all.top, bub.left - m, all.bottom), Rect(bub.right + m, all.top, all.right, all.bottom),
            Rect(all.left, all.top, all.right, bub.top - m), Rect(all.left, bub.bottom + m, all.right, all.bottom),
        ).filter { it.width() >= wide && it.height() > 0 }.maxByOrNull { it.height() } ?: all
    }

    /** Params x and y that put a window measured for `room` in its middle: the system adds [insets]. */
    private fun questionX(v: View, room: Rect) = room.left + (room.width() - v.measuredWidth) / 2 - insets().x
    private fun questionY(v: View, room: Rect) = room.top + (room.height() - v.measuredHeight) / 2 - insets().y

    private fun closeQuestion(q: Question) {
        hide(q.root)
        if (question === q) question = null
        dropLook()
        wake.trySend(Unit)
    }

    // ---- hooks: main-thread state, posted ----------------------------------------------------

    override fun label(label: String, detail: String?) = ui {
        if (label == "Listening") {
            // The brain's idle label. This phone's microphone is closed then (phase 8 opens it only while the user
            // holds the bubble), so the bubble does not say Listening: a finished task keeps its Done or its Error.
            if (!failed && state != State.Done) state = State.Idle
            step = null
        } else {
            val known = State.entries.firstOrNull { it.name == label }
            if (known != null && !failed) state = known
            step = detail ?: label.takeIf { known == null }
        }
        render()
    }

    override fun say(text: String) = ui { answered = true; tell(text) }

    override fun ran(line: String, error: String?) = ui {
        val l = runCatching { parseLine(line) }.getOrNull()
        // These go with an answer: a mark on the screen, a note, the `done` line.
        if (l?.isShow != true && (l !is Line.NoInput || l.verb == "inspect")) answered = false
    }

    /** Main thread. */
    private fun tell(text: String) {
        caption = text
        render()
        // Phase 8: spoken too when the user turned it on, and never after Stop (rule 7).
        if (!stopPressed && Settings(service).speakReplies) (speaker ?: AndroidSpeaker(service).also { speaker = it }).speak(text)
    }

    override fun task(update: TaskUpdated) = ui {
        if (update.state == "done" && !failed) {
            state = State.Done
            // The answer to a question often comes only here. After an answer it is a word about the task ("Told the user …").
            if (!answered) update.closing?.let(::tell)
        }
        render()
    }

    override fun error(code: String, message: String) = ui {
        failed = true
        state = State.Error
        caption = message
        render()
    }

    override fun ink(mark: Ink) { inks.trySend(mark) }

    // ---- ink ----------------------------------------------------------------------------------

    /** One mark, screen pixels. `box` is the shape's own area; `label` goes in `labelBox`. */
    internal data class Mark(
        val kind: String, val box: RectF, val label: String?, val labelBox: RectF?, val until: Long,
        val a: PointF? = null, val b: PointF? = null,
    ) {
        /** Everything it paints. */
        val bounds: RectF get() = RectF(box).apply { labelBox?.let(::union) }
    }

    private val inks = Channel<Ink>(Channel.UNLIMITED)
    private var inkView: InkView? = null
    private val live = MutableStateFlow(0)
    /** Measures labels on the ink worker (a Paint is not shared between threads). */
    private val measure = Paint().apply { textSize = sp(Tuning.TEXT_SP) }

    /** Main thread: the marks on screen now. */
    internal fun marks(): List<Mark> = inkView?.live().orEmpty()

    /** The ink worker: one mark after the other, so a clear removes what came before it. */
    private suspend fun draw(m: Ink) {
        if (m is Ink.Clear) { withContext(Dispatchers.Main) { inkView?.clear() }; return }
        if (inkView == null) return
        val mark = markOf(m) ?: return
        // Rule 4: password fields read now, off the main thread. Unreadable: nothing is drawn.
        val pw = passwords()
        if (pw == null || pw.any { RectF.intersects(RectF(it), mark.bounds) }) {
            Log.i(TAG, "a mark is not drawn: ${if (pw == null) "the screen cannot be read" else "it is over a password field"}")
            return
        }
        withContext(Dispatchers.Main) { inkView?.add(mark) }
    }

    /**
     * Rule 4 while marks stay up: a password field that comes under one takes it down.
     * ponytail: a field that comes and goes again within one interval can be drawn over for that
     * long. If that matters, recheck on the service's accessibility events too.
     */
    private suspend fun recheck() {
        while (true) {
            live.first { it > 0 }
            delay(Tuning.INK_RECHECK_MS)
            val pw = passwords()
            withContext(Dispatchers.Main) { inkView?.keep { m -> pw != null && pw.none { RectF.intersects(RectF(it), m.bounds) } } }
        }
    }

    /** Every password field of every other app's window now, or null when any tree cannot be read. */
    private fun passwords(): List<Rect>? {
        val ws = service.readWindows() ?: return null
        val out = mutableListOf<Rect>()
        for (w in ws) {
            if (w.pkg == service.packageName) continue
            val root = w.root ?: return null
            try { readTree(root, null, out) } catch (_: TreeUnreadable) { return null }
        }
        return out
    }

    private fun markOf(m: Ink): Mark? {
        val now = SystemClock.uptimeMillis()
        val guide = now + Tuning.GUIDE_MARK_MS
        val r = dp(Tuning.INK_DOT_DP).toFloat()
        fun dot(x: Double, y: Double) = RectF(x.toFloat() - r, y.toFloat() - r, x.toFloat() + r, y.toFloat() + r)
        fun rect(q: List<Double>) = RectF(q[0].toFloat(), q[1].toFloat(), (q[0] + q[2]).toFloat(), (q[1] + q[3]).toFloat())
        fun mark(kind: String, box: RectF, label: String?, until: Long, a: PointF? = null, b: PointF? = null) =
            Mark(kind, box, label?.takeIf { it.isNotBlank() }, label?.takeIf { it.isNotBlank() }?.let { labelBox(it, box, kind == "text") }, until, a, b)
        fun line(kind: String, a: PointF, b: PointF, label: String?, until: Long) =
            mark(kind, RectF(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y)).apply { inset(-r, -r) }, label, until, a, b)
        return when (m) {
            is Ink.Point -> mark("point", dot(m.x, m.y), m.label, guide)
            // `point #N`: the element outlined 4 px out, as the Mac does (ClientSession.show).
            is Ink.Outline -> mark("outline", rect(m.rect).apply { inset(-4f, -4f) }, m.label, guide)
            is Ink.Circle -> mark("circle", RectF((m.x - m.r).toFloat(), (m.y - m.r).toFloat(), (m.x + m.r).toFloat(), (m.y + m.r).toFloat()), null, guide)
            is Ink.Arrow -> line("arrow", PointF(m.x1.toFloat(), m.y1.toFloat()), PointF(m.x2.toFloat(), m.y2.toFloat()), null, guide)
            is Ink.Highlight -> mark("highlight", rect(m.rect), null, guide)
            is Ink.Planned -> planned(m.gesture, now + Tuning.INK_TTL_MS, ::dot, ::mark, ::line)
            is Ink.Draw -> {
                // As the Mac draws `ink.draw` (ClientSession.ink): x, y the top-left corner, w (or r*2, or 40),
                // h (or w), in frame pixels, through the frame's mapping.
                val map = m.mapping ?: return null
                val p = org.json.JSONObject(m.draw.params.toString())
                fun num(k: String) = p.optDouble(k).takeIf { it.isFinite() }
                val x = num("x") ?: 0.0; val y = num("y") ?: 0.0
                val w = num("w") ?: num("r")?.let { it * 2 } ?: 40.0
                val h = num("h") ?: w
                fun sx(v: Double) = map.toScreenX(floor(v).toInt()).toFloat()
                fun sy(v: Double) = map.toScreenY(floor(v).toInt()).toFloat()
                val box = RectF(sx(x), sy(y), sx(x + w), sy(y + h))
                val label = p.optString("text").takeIf { p.has("text") }
                val until = now + (m.draw.ttlMs ?: Tuning.INK_TTL_MS)
                // ponytail: four shapes cover the brain's ink (rect, circle); anything else is drawn as a box.
                when (m.draw.shape) {
                    "circle", "ellipse", "oval" -> mark("circle", box, label, until)
                    "arrow", "line" -> line("arrow", PointF(box.left, box.top), PointF(box.right, box.bottom), label, until)
                    "highlight" -> mark("highlight", box, label, until)
                    else -> mark("outline", box, label, until)
                }
            }
            Ink.Clear -> null
        }
    }

    /** Dry-run's marker: where the step would have acted, and what it would have done. */
    private fun planned(
        g: Gesture, until: Long, dot: (Double, Double) -> RectF,
        mark: (String, RectF, String?, Long, PointF?, PointF?) -> Mark, line: (String, PointF, PointF, String?, Long) -> Mark,
    ): Mark {
        val what = "Dry-run: ${g.describe()}"
        return when (g) {
            is Gesture.Tap -> mark("plan", dot(g.x, g.y), what, until, null, null)
            is Gesture.LongPress -> mark("plan", dot(g.x, g.y), what, until, null, null)
            is Gesture.DoubleTap -> mark("plan", dot(g.x, g.y), what, until, null, null)
            is Gesture.Scroll -> mark("plan", dot(g.x, g.y), what, until, null, null)
            is Gesture.Drag -> line("arrow", PointF(g.x1.toFloat(), g.y1.toFloat()), PointF(g.x2.toFloat(), g.y2.toFloat()), what, until)
            // No place on screen: the words alone, under the status bar.
            else -> { val d = display(); val y = d.height() / 12f; mark("text", RectF(0f, y, d.width().toFloat(), y), what, until, null, null) }
        }
    }

    /** Where a label goes: under the shape (or on it, for text alone), on screen. */
    private fun labelBox(label: String, box: RectF, on: Boolean): RectF {
        val pad = dp(Tuning.PAD_DP / 2).toFloat()
        val w = measure.measureText(label) + 2 * pad
        val h = measure.fontSpacing + 2 * pad
        val d = display()
        val left = (box.centerX() - w / 2).coerceIn(0f, (d.width() - w).coerceAtLeast(0f))
        // Under the shape, or above it when that would be off the bottom of the screen.
        val below = box.bottom + pad
        val top = if (on) box.centerY() - h / 2 else if (below + h > d.height()) box.top - pad - h else below
        return RectF(left, top, left + w, top + h)
    }

    /** The full-screen layer that draws the marks. It takes no touches and no focus. */
    private inner class InkView(context: Context) : View(context) {
        private val marks = mutableListOf<Mark>()
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(Tuning.INK_STROKE_DP).toFloat(); color = INK }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = INK }
        private val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = INK and 0x00FFFFFF or 0x55000000 }
        private val dashed = Paint(stroke).apply { pathEffect = DashPathEffect(floatArrayOf(dp(6).toFloat(), dp(4).toFloat()), 0f) }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(Tuning.TEXT_SP); color = c(R.color.ink) }
        private val labelBack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c(R.color.surface) }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun live(): List<Mark> { expire(); return marks.toList() }
        fun add(m: Mark) { marks += m; changed() }
        fun clear() { marks.clear(); changed() }
        fun keep(ok: (Mark) -> Boolean) { if (marks.removeAll { !ok(it) }) changed() }

        private fun expire() { if (marks.removeAll { it.until <= SystemClock.uptimeMillis() }) live.value = marks.size }
        private fun changed() { live.value = marks.size; invalidate() }

        override fun onDraw(canvas: Canvas) {
            expire()
            val at = IntArray(2).also(::getLocationOnScreen)
            canvas.save()
            canvas.translate(-at[0].toFloat(), -at[1].toFloat())
            for (m in marks) {
                when (m.kind) {
                    "point" -> canvas.drawOval(m.box, fill)
                    "plan" -> canvas.drawOval(m.box, dashed)
                    "outline" -> canvas.drawRect(m.box, stroke)
                    "circle" -> canvas.drawOval(m.box, stroke)
                    "highlight" -> canvas.drawRect(m.box, soft)
                    "arrow" -> arrow(canvas, m.a!!, m.b!!)
                }
                val lb = m.labelBox ?: continue
                canvas.drawRoundRect(lb, dp(Tuning.CORNER_DP).toFloat(), dp(Tuning.CORNER_DP).toFloat(), labelBack)
                canvas.drawText(m.label!!, lb.left + dp(Tuning.PAD_DP / 2), lb.top + dp(Tuning.PAD_DP / 2) - label.ascent(), label)
            }
            canvas.restore()
            marks.minOfOrNull { it.until }?.let { postInvalidateDelayed((it - SystemClock.uptimeMillis()).coerceAtLeast(16)) }
        }

        private fun arrow(c: Canvas, a: PointF, b: PointF) {
            c.drawLine(a.x, a.y, b.x, b.y, stroke)
            val t = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
            val len = dp(Tuning.INK_DOT_DP * 2).toFloat()
            for (s in listOf(-0.5, 0.5)) c.drawLine(b.x, b.y, b.x - len * cos(t + s).toFloat(), b.y - len * sin(t + s).toFloat(), stroke)
        }
    }

    companion object {
        /** States with no task running. */
        private val IDLE = setOf(State.Idle, State.Done, State.Error)
        private const val TAG = "Freefall"
        internal const val DRIVE_OFF = "Drive is off. Turn it on in the Freefall app, under Drive."
        internal const val NOTHING_HEARD = "Nothing heard."
        /** Phase 12: the work word alone, with no sentence before it. */
        internal const val SAY_WHAT = "Say your word and then the task, such as: freefall, open the clock."
        /** Phase 12: errors that switch Keep listening off at once. */
        private val FATAL = setOf(AndroidRecogniser.NO_MIC, AndroidRecogniser.NO_LANGUAGE, AndroidRecogniser.NO_RECOGNISER)

        /** Phase 12: the "Try your words" line, for the app's own screen only. */
        internal fun tried(text: String, r: Heard): String = "Heard: \u201c$text\u201d. " + when (r) {
            is Heard.Task -> "That starts the task \u201c${r.text}\u201d."
            is Heard.Steer -> "That adds \u201c${r.text}\u201d to the running task."
            Heard.Stop -> "That stops the running task."
            Heard.Ask -> "That is your work word alone: the sentence before it would be the task."
            Heard.Other -> "Not said to Freefall: nothing happens."
            Heard.Drop -> "Nothing happens now."
        }
        /** Stop's red, under white words (AppShellTest.everyTextColourKeepsItsContrast). */
        internal const val STOP = 0xFFD93025.toInt()
        /** The marks' colour: far from the fixture's blue, cover pink and password yellow. */
        internal const val INK = 0xFF00C853.toInt()
    }
}
