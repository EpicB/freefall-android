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
 * down, [MOVE_MS] of sliding up by [MOVE_PX], [MOVE_MS] of rest, and again. `play` and `wheel`
 * are whole other screens (see [play] and [wheel]).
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("second", false)) return setContentView(TextView(this).apply {
            text = "Second screen"; setBackgroundColor(FIXTURE_COLOR)
        })
        if (intent.getBooleanExtra("play", false)) return setContentView(play())
        if (intent.getBooleanExtra("wheel", false)) return setContentView(wheel())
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
}
