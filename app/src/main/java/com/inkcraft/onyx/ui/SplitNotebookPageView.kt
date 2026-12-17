package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import kotlin.math.max

/**
 * Interactive full-width scrollable & pinch-zoomable E-Ink viewer for the Top Half
 * of InkCraft's 50/50 Top-Bottom Split Screen mode.
 *
 * Fits the reference notebook/PDF page to 100% width by default so textbook problems & notes
 * remain large and sharp in a half-screen pane; scroll smoothly vertically with 1 finger or stylus,
 * pinch-zoom up to 3.5x, or double-tap to reset zoom.
 */
class SplitNotebookPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var pageBitmap: Bitmap? = null
    private val drawMatrix = Matrix()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private var baseScale = 1f
    private var userScale = 1f
    private var offsetX = 0f
    private var offsetY = 0f

    private var isDragging = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val prevScale = userScale
                val nextScale = (userScale * detector.scaleFactor).coerceIn(1f, 3.5f)
                if (nextScale != prevScale) {
                    val ratio = nextScale / prevScale
                    val fx = detector.focusX
                    val fy = detector.focusY
                    offsetX = fx - (fx - offsetX) * ratio
                    offsetY = fy - (fy - offsetY) * ratio
                    userScale = nextScale
                    clampOffsets()
                    invalidate()
                }
                return true
            }
        },
    )

    private val tapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                resetZoomToWidthFit()
                return true
            }
        },
    )

    fun setPageBitmap(bitmap: Bitmap?) {
        val old = pageBitmap
        pageBitmap = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) {
            old.recycle()
        }
        recomputeBaseScale(resetScroll = true)
        invalidate()
        runCatching { EpdController.invalidate(this, UpdateMode.DU) }
    }

    fun releaseBitmap() {
        val old = pageBitmap
        pageBitmap = null
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeBaseScale(resetScroll = false)
    }

    private fun recomputeBaseScale(resetScroll: Boolean) {
        val bmp = pageBitmap
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0) return
        // Width-fit by default so portrait PDFs & notes fill the full width of the top 50% pane!
        baseScale = width.toFloat() / bmp.width.toFloat()
        if (resetScroll) {
            userScale = 1f
            offsetX = 0f
            offsetY = 0f
        }
        clampOffsets()
    }

    private fun resetZoomToWidthFit() {
        userScale = 1f
        offsetX = 0f
        offsetY = 0f
        clampOffsets()
        invalidate()
        runCatching { EpdController.invalidate(this, UpdateMode.DU) }
    }

    private fun clampOffsets() {
        val bmp = pageBitmap
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0) return
        val totalScale = baseScale * userScale
        val contentW = bmp.width * totalScale
        val contentH = bmp.height * totalScale

        offsetX = if (contentW <= width) {
            (width - contentW) * 0.5f
        } else {
            offsetX.coerceIn(width - contentW, 0f)
        }

        offsetY = if (contentH <= height) {
            (height - contentH) * 0.5f
        } else {
            offsetY.coerceIn(height - contentH, 0f)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        tapDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                lastTouchX = event.x
                lastTouchY = event.y
                isDragging = true
                runCatching { EpdController.setViewDefaultUpdateMode(this, UpdateMode.DU) }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress) {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        val x = event.getX(idx)
                        val y = event.getY(idx)
                        val dx = x - lastTouchX
                        val dy = y - lastTouchY
                        lastTouchX = x
                        lastTouchY = y
                        offsetX += dx
                        offsetY += dy
                        clampOffsets()
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val upIdx = event.actionIndex
                if (event.getPointerId(upIdx) == activePointerId) {
                    val newIdx = if (upIdx == 0) 1 else 0
                    if (newIdx < event.pointerCount) {
                        activePointerId = event.getPointerId(newIdx)
                        lastTouchX = event.getX(newIdx)
                        lastTouchY = event.getY(newIdx)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                runCatching {
                    EpdController.resetViewUpdateMode(this)
                    EpdController.invalidate(this, UpdateMode.DU)
                }
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        val bmp = pageBitmap ?: return
        if (bmp.isRecycled) return
        val totalScale = max(0.05f, baseScale * userScale)
        drawMatrix.reset()
        drawMatrix.postScale(totalScale, totalScale)
        drawMatrix.postTranslate(offsetX, offsetY)
        canvas.drawBitmap(bmp, drawMatrix, bmpPaint)
    }
}
