package freefall.android

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min

/**
 * Phase 13: Freefall's drop (docs/favicon.svg, its 64 x 64 path) beside the bubble's label, coloured by the state,
 * with a glyph and a ring as upstream's BuddyView has them. Everything is drawn inside the view's own bounds:
 * no glow or shadow outside the window (rule 5).
 */
internal class DropView(context: Context) : View(context) {
    enum class Glyph { None, Pause, Alert, Check }

    private var glyph = Glyph.None
    private var ring: Int? = null
    private var spin = false
    private var turn = 0f
    private var spinner: ValueAnimator? = null

    private val path = Path().apply {
        moveTo(6f, 4f); lineTo(44f, 15f)
        cubicTo(55f, 18f, 62f, 28f, 62f, 38f); cubicTo(62f, 52f, 51f, 62f, 38f, 62f); cubicTo(27f, 62f, 18f, 55f, 15f, 45f)
        close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f; color = 0xFFFFFFFF.toInt() }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** The drop's three gradient stops (top left to bottom right), its glyph and its colour, and the ring: none, still, or turning. */
    fun show(stops: IntArray, glyph: Glyph, glyphColour: Int, ring: Int?, spin: Boolean) {
        fill.shader = LinearGradient(0f, 0f, 64f, 64f, stops, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        this.glyph = glyph; mark.color = glyphColour
        this.ring = ring; this.spin = spin
        ring?.let { ringPaint.color = it }
        animateRing()
        invalidate()
    }

    /** Turns only while a task runs and the system's animations are on: with them off the ring stands still. */
    private fun animateRing() {
        val want = spin && ring != null && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()
        if (want && spinner == null) spinner = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = Tuning.SPIN_MS; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { turn = it.animatedValue as Float; invalidate() }
            start()
        }
        if (!want) { spinner?.cancel(); spinner = null }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animateRing() }
    override fun onDetachedFromWindow() { spinner?.cancel(); spinner = null; super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val side = min(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        val cx = paddingLeft + (width - paddingLeft - paddingRight) / 2f
        val cy = paddingTop + (height - paddingTop - paddingBottom) / 2f
        ring?.let {
            val w = side * 0.06f
            ringPaint.strokeWidth = w
            val r = side / 2 - w
            val box = RectF(cx - r, cy - r, cx + r, cy + r)
            if (spin) { ringPaint.alpha = 255; canvas.drawArc(box, turn - 90f, 110f, false, ringPaint) }
            else canvas.drawOval(box, ringPaint)
        }
        // The drop is 56 x 58 of its 64 box; with a ring it sits inside it.
        val k = side * (if (ring != null) 0.62f else 0.82f) / 58f
        canvas.save()
        canvas.translate(cx - 34f * k, cy - 33f * k)
        canvas.scale(k, k)
        canvas.drawPath(path, fill)
        canvas.drawPath(path, edge)
        when (glyph) {
            Glyph.None -> { canvas.save(); canvas.rotate(-40f, 33f, 27f); canvas.drawOval(24f, 21.5f, 42f, 32.5f, shine); canvas.restore() }
            Glyph.Pause -> { mark.style = Paint.Style.FILL; canvas.drawRoundRect(30f, 31f, 35f, 47f, 2f, 2f, mark); canvas.drawRoundRect(41f, 31f, 46f, 47f, 2f, 2f, mark) }
            Glyph.Alert -> { mark.style = Paint.Style.FILL; canvas.drawRoundRect(35.5f, 27f, 40.5f, 42f, 2.5f, 2.5f, mark); canvas.drawCircle(38f, 48.5f, 3f, mark) }
            Glyph.Check -> {
                mark.style = Paint.Style.STROKE; mark.strokeWidth = 5f
                canvas.drawPath(Path().apply { moveTo(28f, 39f); lineTo(35f, 46f); lineTo(48f, 32f) }, mark)
            }
        }
        canvas.restore()
    }
}

/** Phase 13: the pill's countdown ring, from the same end time the code counts to; the seconds left inside it. */
internal class CountdownView(context: Context, track: Int, arc: Int, ink: Int, textPx: Float) : View(context) {
    private var left = 1f
    private var seconds = ""
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = track }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = arc; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = textPx; textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO } // the line beside it says the same in words

    fun show(share: Float, s: Int) { left = share.coerceIn(0f, 1f); seconds = s.toString(); invalidate() }

    override fun onDraw(canvas: Canvas) {
        val side = min(width, height).toFloat()
        val w = side * 0.08f
        trackPaint.strokeWidth = w; arcPaint.strokeWidth = w
        val r = side / 2 - w
        val box = RectF(width / 2f - r, height / 2f - r, width / 2f + r, height / 2f + r)
        canvas.drawOval(box, trackPaint)
        canvas.drawArc(box, -90f, 360f * left, false, arcPaint)
        canvas.drawText(seconds, width / 2f, height / 2f - (text.ascent() + text.descent()) / 2, text)
    }
}
