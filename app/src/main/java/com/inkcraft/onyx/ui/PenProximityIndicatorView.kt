package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/**
 * Fixed-width, zero-layout-pass E-Ink status pill for stylus proximity (PEN: AWAY / NEAR / DOWN).
 *
 * Updates strictly via [invalidate] without calling setText / setBackgroundResource / requestLayout
 * or EpdController.invalidate, so the Top Bar never shifts and the screen never flashes/refreshes.
 */
class PenProximityIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    enum class State(val label: String, val filled: Boolean) {
        AWAY("PEN: AWAY", false),
        NEAR("PEN: NEAR", true),
        DOWN("PEN: DOWN", true),
    }

    private var state: State = State.AWAY
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val strokePx = 1.2f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = strokePx
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 10f * resources.displayMetrics.scaledDensity
    }

    fun setState(next: State) {
        if (state == next) return
        state = next
        // Pure redraw of this fixed-size 76x28dp rect — ZERO requestLayout(), ZERO screen refresh!
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = strokePx * 0.6f
        rect.set(inset, inset, w - inset, h - inset)
        val radius = h * 0.5f

        if (state.filled) {
            fillPaint.color = Color.BLACK
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            textPaint.color = Color.WHITE
        } else {
            fillPaint.color = Color.WHITE
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.drawRoundRect(rect, radius, radius, borderPaint)
            textPaint.color = Color.BLACK
        }

        val fm = textPaint.fontMetrics
        val baseline = (h - fm.ascent - fm.descent) * 0.5f
        canvas.drawText(state.label, w * 0.5f, baseline, textPaint)
    }
}
