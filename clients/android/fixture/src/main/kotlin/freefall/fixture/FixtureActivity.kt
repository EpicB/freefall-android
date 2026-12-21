package freefall.fixture

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.ScrollView
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView

/**
 * Test app for the instrumented tests, like upstream's FixtureApp. Its layout is fixed:
 * a text field, a password field, a button, a result line, on a solid background (so that black
 * in a frame means "cut out").
 *
 * Extras: `secure` sets FLAG_SECURE; `no_password` leaves the password field out;
 * `hidden_password` adds a second password field that is not
 * important for accessibility; `revealed_password` adds one that shows its text ([REVEALED]), as
 * after an app's "show password" switch; `yellow_password` paints the password field
 * [PASSWORD_COLOR]; `moving_password` paints it and moves it: a jump up, [MOVE_MS] of sliding
 * down by [MOVE_PX], [MOVE_MS] of rest, and again; `pan` puts the fields at the bottom, gives the
 * password field the focus and shows the keyboard, so the window slides its content up. The
 * `cover` build (package freefall.fixture.cover) is a small floating window in another colour at
 * [COVER_X], [COVER_Y], [COVER_W] x [COVER_H]; with `moving_window` the whole window moves: a jump
 * down, [MOVE_MS] of sliding up by [MOVE_PX], [MOVE_MS] of rest, and again. `play`, `wheel` and
 * `board` are whole other screens (see [play], [wheel] and [board]).
 */
class FixtureActivity : Activity() {
    companion object {
        const val FIXTURE_COLOR = 0xFF2E6FD8.toInt()
        const val COVER_COLOR = 0xFFE0209A.toInt()
        const val COVER_X = 540
        const val COVER_Y = 1300
        const val COVER_W = 480
        const val COVER_H = 700
        const val PASSWORD_COLOR = 0xFFFFE000.toInt()
        const val REVEALED = "hunter2"
        const val MOVE_MS = 600L
        const val MOVE_PX = 900f
        const val PAD_H = 500
        const val LIST_H = 1000
        const val ROWS = 100
        const val ROW_H = 100
        const val CELL = 180
        const val CELLS = 5
        const val TRAY_H = 600
        const val PIECE = 120
        const val LIFT_PX = 200
        const val PIECE_COLOR = 0xFFFFA000.toInt()
        const val MARK_COLOR = 0xFF20C040.toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("second", false)) return setContentView(TextView(this).apply {
            text = "Second screen"; setBackgroundColor(FIXTURE_COLOR)
        })
        if (intent.getBooleanExtra("play", false)) return setContentView(play())
        if (intent.getBooleanExtra("wheel", false)) return setContentView(wheel())
        if (intent.getBooleanExtra("board", false)) return setContentView(board())
        val cover = packageName.endsWith(".cover")
        if (intent.getBooleanExtra("secure", false)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val query = EditText(this).apply { hint = "Search"; inputType = InputType.TYPE_CLASS_TEXT }
        val password = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val result = TextView(this)
        val search = Button(this).apply {
            text = "Search"
            setOnClickListener { result.text = "Results for ${query.text}" }
        }
        val views = mutableListOf<View>(query, password, search, result)
        if (intent.getBooleanExtra("no_password", false)) views.remove(password)
        if (intent.getBooleanExtra("hidden_password", false)) {
            views += EditText(this).apply {
                hint = "Hidden"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        if (intent.getBooleanExtra("revealed_password", false)) {
            views += EditText(this).apply {
                hint = "Revealed"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                transformationMethod = null // what a "show password" switch does: isPassword is false from here on
                setText(REVEALED)
            }
        }
        val moving = intent.getBooleanExtra("moving_password", false)
        if (moving || intent.getBooleanExtra("yellow_password", false)) password.setBackgroundColor(PASSWORD_COLOR)
        if (moving) {
            // Drawn last, so nothing covers it on its way. Positions come from the clock, not from animators
            // (the tests run with animations off).
            views.remove(password); views += password
            password.post(object : Runnable {
                override fun run() {
                    val t = SystemClock.uptimeMillis() % (2 * MOVE_MS)
                    password.translationY = if (t < MOVE_MS) MOVE_PX * t / MOVE_MS else MOVE_PX
                    password.postOnAnimation(this)
                }
            })
        }
        val pan = intent.getBooleanExtra("pan", false)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            setBackgroundColor(if (cover) COVER_COLOR else FIXTURE_COLOR)
            if (pan) gravity = Gravity.BOTTOM
            views.forEach(::addView)
        })
        if (pan) {
            // The keyboard comes up over the fields, and the window slides its content up to keep the password field in view.
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            password.requestFocus()
        }
        if (cover) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            // Touches outside go to the fixture, so the fixture stays in the accessibility window list.
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            window.setGravity(Gravity.TOP or Gravity.START)
            window.setLayout(COVER_W, COVER_H)
            window.attributes = window.attributes.apply { x = COVER_X; y = COVER_Y }
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(COVER_COLOR))
            if (intent.getBooleanExtra("moving_window", false)) {
                val decor = window.decorView
                decor.post(object : Runnable {
                    override fun run() {
                        val t = SystemClock.uptimeMillis() % (2 * MOVE_MS)
                        val up = if (t < MOVE_MS) MOVE_PX * t / MOVE_MS else MOVE_PX
                        window.attributes = window.attributes.apply { y = COVER_Y - up.toInt() }
                        decor.postOnAnimation(this)
                    }
                })
            }
        } else {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(FIXTURE_COLOR))
        }
    }

    /**
     * The `play` screen, for the acting tests. Top to bottom: `pad` (a [PAD_H] px tall area that
     * says what reached it: `tap`, `double tap`, `long press`, `stroke DX DY` from real touches,
     * `click N` and `long click` from accessibility actions), `field` (text "abc", IME action
     * Search, which says `editor search` in `editor`), `scrolled` (the list's scrollY) and a
     * [LIST_H] px list of [ROWS] rows of [ROW_H] px.
     */
    private fun play(): View {
        val said = TextView(this).apply { text = "pad: none" }
        val editor = TextView(this).apply { text = "editor: none" }
        val scrolled = TextView(this).apply { text = "scrolled 0" }
        var clicks = 0
        val pad = object : View(this) {
            var down: MotionEvent? = null
            val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean { said.text = "pad: tap"; return true }
                override fun onDoubleTap(e: MotionEvent): Boolean { said.text = "pad: double tap"; return true }
                override fun onLongPress(e: MotionEvent) { said.text = "pad: long press" }
            })
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) down = MotionEvent.obtain(e)
                if (e.actionMasked == MotionEvent.ACTION_UP) down?.let { d ->
                    val dx = (e.rawX - d.rawX).toInt(); val dy = (e.rawY - d.rawY).toInt()
                    if (Math.abs(dx) > 100 || Math.abs(dy) > 100) said.text = "pad: stroke $dx $dy"
                }
                detector.onTouchEvent(e)
                return true
            }
        }.apply {
            setBackgroundColor(0xFF1B4FA0.toInt())
            contentDescription = "pad"
            setOnClickListener { clicks++; said.text = "pad: click $clicks" }
            setOnLongClickListener { said.text = "pad: long click"; true }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, PAD_H)
        }
        val field = EditText(this).apply {
            setText("abc"); hint = "field"; isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ -> editor.text = if (action == EditorInfo.IME_ACTION_SEARCH) "editor search" else "editor $action"; true }
        }
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            repeat(ROWS) { i -> addView(TextView(context).apply { text = "row $i"; height = ROW_H }) }
        }
        val list = ScrollView(this).apply {
            addView(rows)
            setOnScrollChangeListener { _, _, y, _, _ -> scrolled.text = "scrolled $y" }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LIST_H)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            setBackgroundColor(FIXTURE_COLOR)
            listOf(said, pad, field, editor, scrolled, list).forEach(::addView)
        }
    }

    /**
     * The `wheel` screen (Phase 10): `wheel H M` (the values) above two stock NumberPickers, hours
     * 0-23 and minutes 0-59, starting at 12 and 30. Their text fields take no focus, so no keyboard comes up.
     */
    private fun wheel(): View {
        val said = TextView(this)
        fun picker(max: Int, start: Int) = NumberPicker(this).apply {
            minValue = 0; maxValue = max; value = start
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        }
        val hours = picker(23, 12)
        val minutes = picker(59, 30)
        fun show() { said.text = "wheel ${hours.value} ${minutes.value}" }
        show()
        hours.setOnValueChangedListener { _, _, _ -> show() }
        minutes.setOnValueChangedListener { _, _, _ -> show() }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            setBackgroundColor(FIXTURE_COLOR)
            addView(said)
            addView(LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; addView(hours); addView(minutes) })
        }
    }

    /**
     * The `board` screen (Phase 11), one view: a [CELLS] x [CELLS] grid of [CELL] px cells from the
     * view's top left, and below it a [TRAY_H] px tray with one [PIECE] px piece in its middle. A touch
     * that goes down on the piece picks it up. While held the piece is drawn [LIFT_PX] above the
     * finger, as a game draws it clear of the thumb, and the cell under the piece's centre is marked.
     * On a lift the piece drops into that cell; outside the grid, or when the touch is cancelled, it
     * goes back to the tray. The read-out above says `board: tray`, `board: held` (held, over no
     * cell), `board: over R,C` or `board: in R,C` (row and column from 0).
     */
    private fun board(): View {
        val said = TextView(this).apply { text = "board: tray" }
        val view = object : View(this) {
            val paint = android.graphics.Paint()
            var cell: Pair<Int, Int>? = null // where the piece lies; null: in the tray
            var held: Pair<Float, Float>? = null // the finger, while it holds the piece
            fun home() = cell?.let { (r, c) -> (c + 0.5f) * CELL to (r + 0.5f) * CELL } ?: (CELLS * CELL / 2f to CELLS * CELL + TRAY_H / 2f)
            fun under(x: Float, y: Float): Pair<Int, Int>? {
                val px = x; val py = y - LIFT_PX
                if (px < 0 || py < 0 || px >= CELLS * CELL || py >= CELLS * CELL) return null
                return (py / CELL).toInt() to (px / CELL).toInt()
            }
            fun show() {
                val h = held
                said.text = when {
                    h != null -> under(h.first, h.second)?.let { (r, c) -> "board: over $r,$c" } ?: "board: held"
                    else -> cell?.let { (r, c) -> "board: in $r,$c" } ?: "board: tray"
                }
                invalidate()
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val (hx, hy) = home()
                        if (Math.abs(e.x - hx) > PIECE / 2 || Math.abs(e.y - hy) > PIECE / 2) return false
                        held = e.x to e.y
                    }
                    MotionEvent.ACTION_MOVE -> if (held != null) held = e.x to e.y
                    MotionEvent.ACTION_UP -> held?.let { cell = under(e.x, e.y); held = null }
                    MotionEvent.ACTION_CANCEL -> if (held != null) { cell = null; held = null }
                }
                show()
                return true
            }
            override fun onDraw(c: android.graphics.Canvas) {
                paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 3f; paint.color = 0xFFFFFFFF.toInt()
                for (r in 0 until CELLS) for (k in 0 until CELLS) c.drawRect(k * CELL.toFloat(), r * CELL.toFloat(), (k + 1) * CELL.toFloat(), (r + 1) * CELL.toFloat(), paint)
                paint.style = android.graphics.Paint.Style.FILL
                val h = held
                val (px, py) = if (h != null) h.first to h.second - LIFT_PX else home()
                if (h != null) under(h.first, h.second)?.let { (r, k) ->
                    paint.color = MARK_COLOR
                    c.drawRect(k * CELL + 6f, r * CELL + 6f, (k + 1) * CELL - 6f, (r + 1) * CELL - 6f, paint)
                }
                paint.color = PIECE_COLOR
                c.drawRect(px - PIECE / 2, py - PIECE / 2, px + PIECE / 2, py + PIECE / 2, paint)
            }
        }.apply {
            contentDescription = "board"
            layoutParams = LinearLayout.LayoutParams(CELLS * CELL, CELLS * CELL + TRAY_H)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            setBackgroundColor(FIXTURE_COLOR)
            addView(said)
            addView(view)
        }
    }
}
