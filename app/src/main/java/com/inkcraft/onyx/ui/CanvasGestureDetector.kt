package com.inkcraft.onyx.ui

import android.view.MotionEvent
import com.inkcraft.onyx.model.ViewportState
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Finger-only touch gesture detector for the Onyx SurfaceView canvas:
 *  - Strictly ignores stylus/eraser events (Onyx SFTouchRender owns stylus at ~15ms).
 *  - 2-finger double-tap -> Undo (reliable on 2 taps, including fast 2->1->2 finger bounce).
 *  - 3-finger double-tap -> Redo.
 *  - Strictly 2-finger-only pan AND pinch-to-zoom (1 finger NEVER pans the page).
 *  - Deliberate single-finger horizontal sweep across >= 45% of width (when at 1x) -> page turn / auto-add page.
 */
class CanvasGestureDetector(
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun getViewport(): ViewportState
        fun getCanvasSize(): Pair<Float, Float>
        fun getContentHeight(): Float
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
        MULTI_TAP_CANDIDATE,
        PINCH_PAN,
    }

    private var mode = Mode.IDLE

    // Single-finger tracking (for deliberate edge-to-edge page swipe ONLY — NEVER pans!)
    private var downX = 0f
    private var downY = 0f

    // Multi-finger tap / double-tap tracking
    private var multiTapPeakFingers = 0
    private var multiTapStartTime = 0L
    private var multiTapStartFocusX = 0f
    private var multiTapStartFocusY = 0f
    private var multiTapStartSpan = 0f
    private var droppedToSingleFingerDuringTwoTap = false
    private var bouncedTwoFingerDoubleTap = false

    private var lastMultiTapEndTime = 0L
    private var lastMultiTapFingers = 0

    // 2-finger pinch/pan tracking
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
                multiTapPeakFingers = 1
                multiTapStartTime = now
                droppedToSingleFingerDuringTwoTap = false
                bouncedTwoFingerDoubleTap = false
                mode = Mode.SINGLE_FINGER_TRACKING
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val count = event.pointerCount
                if (mode == Mode.MULTI_TAP_CANDIDATE &&
                    count == 2 &&
                    multiTapPeakFingers == 2 &&
                    droppedToSingleFingerDuringTwoTap &&
                    (now - multiTapStartTime) <= DOUBLE_TAP_GAP_MS
                ) {
                    // User lifted one finger slightly and tapped the 2nd tap without lifting the other finger completely
                    bouncedTwoFingerDoubleTap = true
                    droppedToSingleFingerDuringTwoTap = false
                } else if (count >= 2 && mode == Mode.PINCH_PAN) {
                    // Re-anchor smoothly if a 2nd finger returned mid-gesture so there is zero jump
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span.coerceAtLeast(10f)
                } else if (count >= 2 && mode != Mode.PINCH_PAN) {
                    multiTapPeakFingers = maxOf(multiTapPeakFingers, count)
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    multiTapStartFocusX = fx
                    multiTapStartFocusY = fy
                    multiTapStartSpan = span
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span.coerceAtLeast(10f)
                    mode = Mode.MULTI_TAP_CANDIDATE
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val (viewW, viewH) = callbacks.getCanvasSize()
                val contentH = callbacks.getContentHeight().coerceAtLeast(viewH)
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        // Intentionally NEVER pan with 1 finger — panning & zooming are strictly 2-finger gestures
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        if (event.pointerCount >= 2 && !bouncedTwoFingerDoubleTap) {
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val moved = hypot(fx - multiTapStartFocusX, fy - multiTapStartFocusY)
                            val spanDelta = abs(span - multiTapStartSpan)
                            if (moved > MULTI_TAP_SLOP_PX || spanDelta > PINCH_SLOP_PX) {
                                mode = Mode.PINCH_PAN
                                activeViewport = callbacks.getViewport()
                                callbacks.onViewportGestureStart(activeViewport)
                                lastFocusX = fx
                                lastFocusY = fy
                                lastSpan = span.coerceAtLeast(10f)
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
                        // Strictly require >= 2 fingers to move or zoom the screen
                        if (event.pointerCount >= 2) {
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val safePrevSpan = lastSpan.coerceAtLeast(10f)
                            val safeSpan = span.coerceAtLeast(10f)
                            val rawScaleFactor = (safeSpan / safePrevSpan).coerceIn(0.75f, 1.35f)
                            val scaleFactor = if (!activeViewport.isScaled && abs(rawScaleFactor - 1f) < 0.014f) {
                                1f
                            } else {
                                rawScaleFactor
                            }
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
                                contentH = contentH,
                            )
                            callbacks.onViewportGestureUpdate(activeViewport)
                        }
                    }

                    Mode.IDLE -> Unit
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.MULTI_TAP_CANDIDATE &&
                    multiTapPeakFingers == 2 &&
                    event.pointerCount == 2
                ) {
                    droppedToSingleFingerDuringTwoTap = true
                }
            }

            MotionEvent.ACTION_UP -> {
                val (viewW, _) = callbacks.getCanvasSize()
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        val vp = callbacks.getViewport()
                        if (!vp.isScaled && viewW > 0f) {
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
                        if (bouncedTwoFingerDoubleTap) {
                            lastMultiTapFingers = 0
                            lastMultiTapEndTime = 0L
                            callbacks.onTwoFingerDoubleTap()
                        } else {
                            val tapDuration = now - multiTapStartTime
                            if (tapDuration <= MULTI_TAP_MAX_DURATION_MS && multiTapPeakFingers in 2..3) {
                                // Measure gap from Tap-1 UP to Tap-2 START so user isn't penalized for Tap-2 duration
                                val gapSincePrevTap = multiTapStartTime - lastMultiTapEndTime
                                if (lastMultiTapFingers == multiTapPeakFingers &&
                                    gapSincePrevTap in 0L..DOUBLE_TAP_GAP_MS
                                ) {
                                    val fingers = multiTapPeakFingers
                                    lastMultiTapFingers = 0
                                    lastMultiTapEndTime = 0L
                                    if (fingers == 2) {
                                        callbacks.onTwoFingerDoubleTap()
                                    } else if (fingers == 3) {
                                        callbacks.onThreeFingerDoubleTap()
                                    }
                                } else {
                                    lastMultiTapFingers = multiTapPeakFingers
                                    lastMultiTapEndTime = now
                                }
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
                        callbacks.onViewportGestureEnd(activeViewport)
                    }

                    Mode.IDLE -> Unit
                }
                mode = Mode.IDLE
                multiTapPeakFingers = 0
                droppedToSingleFingerDuringTwoTap = false
                bouncedTwoFingerDoubleTap = false
            }

            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PINCH_PAN) {
                    callbacks.onViewportGestureEnd(activeViewport)
                }
                mode = Mode.IDLE
                multiTapPeakFingers = 0
                droppedToSingleFingerDuringTwoTap = false
                bouncedTwoFingerDoubleTap = false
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
        // Tuned specifically for 300 PPI Go 10.3 so natural 2-finger landing pad shift
        // never hijacks Tap 1 as a pinch gesture while keeping 2-finger pan/zoom responsive.
        private const val MULTI_TAP_SLOP_PX = 90f
        private const val PINCH_SLOP_PX = 75f
        private const val MULTI_TAP_MAX_DURATION_MS = 420L
        private const val DOUBLE_TAP_GAP_MS = 560L
        private const val SWIPE_WIDTH_FRACTION = 0.45f
        private const val SWIPE_HORIZONTAL_RATIO = 2.1f
    }
}
