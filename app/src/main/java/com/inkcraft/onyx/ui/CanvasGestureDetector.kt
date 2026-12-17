package com.inkcraft.onyx.ui

import android.view.MotionEvent
import com.inkcraft.onyx.model.ViewportState
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Finger-only touch gesture detector for the Onyx SurfaceView canvas:
 *  - Strictly ignores stylus/eraser events (Onyx SFTouchRender owns stylus at ~15ms).
 *  - 2-finger double-tap -> Undo.
 *  - 3-finger double-tap -> Redo.
 *  - 2-finger pinch-to-zoom & pan (plus 1-finger pan while zoomed > 1x).
 *  - Deliberate single-finger horizontal sweep across >= 45% of width (when at 1x) -> page turn / auto-add page.
 */
class CanvasGestureDetector(
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun getViewport(): ViewportState
        fun getCanvasSize(): Pair<Float, Float>
        fun onTwoFingerDoubleTap()
        fun onThreeFingerDoubleTap()
        fun onViewportGestureStart(baseViewport: ViewportState)
        fun onViewportGestureUpdate(newViewport: ViewportState)
        fun onViewportGestureEnd(finalViewport: ViewportState)
        fun onSwipeNextPage()
        fun onSwipePrevPage()
    }

    private enum class Mode {
        IDLE,
        SINGLE_FINGER_TRACKING,
        SINGLE_FINGER_PAN,
        MULTI_TAP_CANDIDATE,
        PINCH_PAN,
    }

    private var mode = Mode.IDLE

    // Single-finger tracking
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f

    // Multi-finger tap / double-tap tracking
    private var multiTapPeakFingers = 0
    private var multiTapStartTime = 0L
    private var multiTapStartFocusX = 0f
    private var multiTapStartFocusY = 0f
    private var multiTapStartSpan = 0f

    private var lastMultiTapTime = 0L
    private var lastMultiTapFingers = 0

    // Pinch/pan tracking
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var lastSpan = 0f
    private var activeViewport = ViewportState.IDENTITY

    fun onTouchEvent(event: MotionEvent): Boolean {
        // Ignore stylus / eraser completely — Onyx hardware owns them
        for (i in 0 until event.pointerCount) {
            val tool = event.getToolType(i)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) {
                return true
            }
        }

        val now = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                multiTapPeakFingers = 1
                multiTapStartTime = now
                mode = Mode.SINGLE_FINGER_TRACKING
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val count = event.pointerCount
                if (count >= 2 && mode != Mode.PINCH_PAN && mode != Mode.SINGLE_FINGER_PAN) {
                    multiTapPeakFingers = maxOf(multiTapPeakFingers, count)
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    multiTapStartFocusX = fx
                    multiTapStartFocusY = fy
                    multiTapStartSpan = span
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span
                    mode = Mode.MULTI_TAP_CANDIDATE
                } else if (count >= 2 && mode == Mode.SINGLE_FINGER_PAN) {
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span
                    mode = Mode.PINCH_PAN
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val (viewW, viewH) = callbacks.getCanvasSize()
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        val vp = callbacks.getViewport()
                        if (vp.isZoomed && hypot(dx, dy) > TOUCH_SLOP_PX) {
                            mode = Mode.SINGLE_FINGER_PAN
                            activeViewport = vp
                            callbacks.onViewportGestureStart(vp)
                            lastX = event.x
                            lastY = event.y
                        }
                    }

                    Mode.SINGLE_FINGER_PAN -> {
                        val dx = event.x - lastX
                        val dy = event.y - lastY
                        lastX = event.x
                        lastY = event.y
                        activeViewport = activeViewport.zoomAndPan(
                            scaleFactor = 1f,
                            focusX = event.x,
                            focusY = event.y,
                            panDx = dx,
                            panDy = dy,
                            viewW = viewW,
                            viewH = viewH,
                        )
                        callbacks.onViewportGestureUpdate(activeViewport)
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        if (event.pointerCount >= 2) {
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val moved = hypot(fx - multiTapStartFocusX, fy - multiTapStartFocusY)
                            val spanDelta = abs(span - multiTapStartSpan)
                            if (moved > MULTI_TAP_SLOP_PX || spanDelta > PINCH_SLOP_PX) {
                                mode = Mode.PINCH_PAN
                                activeViewport = callbacks.getViewport()
                                callbacks.onViewportGestureStart(activeViewport)
                                lastFocusX = fx
                                lastFocusY = fy
                                lastSpan = span.coerceAtLeast(1f)
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
                        if (event.pointerCount >= 2) {
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val safePrevSpan = lastSpan.coerceAtLeast(10f)
                            val safeSpan = span.coerceAtLeast(10f)
                            val scaleFactor = (safeSpan / safePrevSpan).coerceIn(0.75f, 1.35f)
                            val panDx = fx - lastFocusX
                            val panDy = fy - lastFocusY
                            lastFocusX = fx
                            lastFocusY = fy
                            lastSpan = safeSpan

                            activeViewport = activeViewport.zoomAndPan(
                                scaleFactor = scaleFactor,
                                focusX = fx,
                                focusY = fy,
                                panDx = panDx,
                                panDy = panDy,
                                viewW = viewW,
                                viewH = viewH,
                            )
                            callbacks.onViewportGestureUpdate(activeViewport)
                        }
                    }

                    Mode.IDLE -> Unit
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.PINCH_PAN && event.pointerCount <= 2) {
                    // Remaining 1 finger: commit zoom/pan cleanly on UP
                }
            }

            MotionEvent.ACTION_UP -> {
                val (viewW, _) = callbacks.getCanvasSize()
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        val vp = callbacks.getViewport()
                        if (!vp.isZoomed && viewW > 0f) {
                            val dx = event.x - downX
                            val dy = event.y - downY
                            val absDx = abs(dx)
                            val absDy = abs(dy)
                            // Deliberate nearly edge-to-edge horizontal swipe (>= 45% screen width)
                            if (absDx >= viewW * SWIPE_WIDTH_FRACTION && absDx > absDy * SWIPE_HORIZONTAL_RATIO) {
                                if (dx < 0f) {
                                    callbacks.onSwipeNextPage()
                                } else {
                                    callbacks.onSwipePrevPage()
                                }
                            }
                        }
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        val elapsed = now - multiTapStartTime
                        if (elapsed <= MULTI_TAP_MAX_DURATION_MS && multiTapPeakFingers in 2..3) {
                            if (lastMultiTapFingers == multiTapPeakFingers &&
                                (now - lastMultiTapTime) <= DOUBLE_TAP_WINDOW_MS
                            ) {
                                val fingers = multiTapPeakFingers
                                lastMultiTapFingers = 0
                                lastMultiTapTime = 0L
                                if (fingers == 2) {
                                    callbacks.onTwoFingerDoubleTap()
                                } else if (fingers == 3) {
                                    callbacks.onThreeFingerDoubleTap()
                                }
                            } else {
                                lastMultiTapFingers = multiTapPeakFingers
                                lastMultiTapTime = now
                            }
                        }
                    }

                    Mode.PINCH_PAN, Mode.SINGLE_FINGER_PAN -> {
                        callbacks.onViewportGestureEnd(activeViewport)
                    }

                    Mode.IDLE -> Unit
                }
                mode = Mode.IDLE
                multiTapPeakFingers = 0
            }

            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PINCH_PAN || mode == Mode.SINGLE_FINGER_PAN) {
                    callbacks.onViewportGestureEnd(activeViewport)
                }
                mode = Mode.IDLE
                multiTapPeakFingers = 0
            }
        }
        return true
    }

    private fun computeFocusAndSpan(event: MotionEvent): Triple<Float, Float, Float> {
        val count = event.pointerCount.coerceAtLeast(1)
        var sumX = 0f
        var sumY = 0f
        for (i in 0 until count) {
            sumX += event.getX(i)
            sumY += event.getY(i)
        }
        val fx = sumX / count
        val fy = sumY / count
        var sumDist = 0f
        for (i in 0 until count) {
            sumDist += hypot(event.getX(i) - fx, event.getY(i) - fy)
        }
        val span = (sumDist / count) * 2f
        return Triple(fx, fy, span)
    }

    companion object {
        // Tuned for 300 PPI high-density displays (Boox Go 10.3) so natural finger wobble
        // during quick 2-finger double-tap Undo never misfires as a pinch/pan gesture.
        private const val TOUCH_SLOP_PX = 28f
        private const val MULTI_TAP_SLOP_PX = 68f
        private const val PINCH_SLOP_PX = 52f
        private const val MULTI_TAP_MAX_DURATION_MS = 380L
        private const val DOUBLE_TAP_WINDOW_MS = 520L
        private const val SWIPE_WIDTH_FRACTION = 0.45f
        private const val SWIPE_HORIZONTAL_RATIO = 2.1f
    }
}
