package freefall.fixture

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
 * down, [MOVE_MS] of sliding up by [MOVE_PX], [MOVE_MS] of rest, and again.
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
}
