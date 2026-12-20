package freefall.fixture

import android.app.Activity
import android.os.Bundle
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
 * Extras: `secure` sets FLAG_SECURE; `hidden_password` adds a second password field that is not
 * important for accessibility. The `cover` build (package freefall.fixture.cover) is a small
 * floating window in another colour at [COVER_X], [COVER_Y], [COVER_W] x [COVER_H].
 */
class FixtureActivity : Activity() {
    companion object {
        const val FIXTURE_COLOR = 0xFF2E6FD8.toInt()
        const val COVER_COLOR = 0xFFE0209A.toInt()
        const val COVER_X = 540
        const val COVER_Y = 1300
        const val COVER_W = 480
        const val COVER_H = 700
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
        if (intent.getBooleanExtra("hidden_password", false)) {
            views += EditText(this).apply {
                hint = "Hidden"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            setBackgroundColor(if (cover) COVER_COLOR else FIXTURE_COLOR)
            views.forEach(::addView)
        })
        if (cover) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            // Touches outside go to the fixture, so the fixture stays in the accessibility window list.
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            window.setGravity(Gravity.TOP or Gravity.START)
            window.setLayout(COVER_W, COVER_H)
            window.attributes = window.attributes.apply { x = COVER_X; y = COVER_Y }
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(COVER_COLOR))
        } else {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(FIXTURE_COLOR))
        }
    }
}
