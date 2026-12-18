package com.inkcraft.onyx.ui

import android.view.MotionEvent
import com.inkcraft.onyx.model.ViewportState
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Finger-only touch gesture detector for the unified Onyx SurfaceView canvas (supports both
 * Fullscreen and Dual-Pane 50/50 Split Screen):
 *  - Strictly ignores stylus/eraser events (Onyx SFTouchRender owns stylus at 0ms).
 *  - 2-finger double-tap -> Undo on whichever pane (Top or Bottom) was tapped.
 *  - 3-finger double-tap -> Redo on whichever pane (Top or Bottom) was tapped.
 *  - Strictly 2-finger-only pan AND pinch-to-zoom independently on Top or Bottom half.
 *  - Deliberate single-finger horizontal sweep across >= 45% of width (when at 1x) -> page turn on that half.
 */
class CanvasGestureDetector(
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun getViewport(anchorY: Float): ViewportState
        /** Returns Triple(paneWidth, paneHeight, paneTopY) for the pane containing [anchorY]. */
        fun getPaneBounds(anchorY: Float): Triple<Float, Float, Float>
        fun getContentHeight(anchorY: Float): Float
        fun onTwoFingerDoubleTap(anchorY: Float)
        fun onThreeFingerDoubleTap(anchorY: Float)
        fun onViewportGestureStart(anchorY: Float, baseViewport: ViewportState)
        fun onViewportGestureUpdate(newViewport: ViewportState)
        fun onViewportGestureEnd(finalViewport: ViewportState)
        fun onSwipeNextPage(anchorY: Float)
        fun onSwipePrevPage(anchorY: Float)
        fun onSingleFingerTap(x: Float, y: Float) {}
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

    // 2-finger pinch/pan tracking (locked to the pane where the 2-finger gesture began)
    private var gestureAnchorY = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var lastSpan = 0f
    private var pinchLockBaseSpan = 0f
    private var pinchZoomUnlocked = false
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
                    bouncedTwoFingerDoubleTap = true
                    droppedToSingleFingerDuringTwoTap = false
                } else if (count >= 2 && mode == Mode.PINCH_PAN) {
                    // Re-anchor smoothly if a 2nd finger returned mid-gesture so there is zero jump
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    lastFocusX = fx
                    lastFocusY = fy
                    val safeSpan = span.coerceAtLeast(10f)
                    lastSpan = safeSpan
                    pinchLockBaseSpan = safeSpan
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
                                gestureAnchorY = multiTapStartFocusY
                                activeViewport = callbacks.getViewport(gestureAnchorY)
                                callbacks.onViewportGestureStart(gestureAnchorY, activeViewport)
                                lastFocusX = fx
                                lastFocusY = fy
                                val safeSpan = span.coerceAtLeast(10f)
                                lastSpan = safeSpan
                                pinchLockBaseSpan = safeSpan
                                // Unlock zoom immediately if the user initiated with a pinch; otherwise lock scale
                                // during pure 2-finger pan until finger distance intentionally spreads/pinches.
                                pinchZoomUnlocked = spanDelta > PINCH_SLOP_PX
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
                        // Strictly require >= 2 fingers to move or zoom the screen
                        if (event.pointerCount >= 2) {
                            val (viewW, viewH, paneTopY) = callbacks.getPaneBounds(gestureAnchorY)
                            val contentH = callbacks.getContentHeight(gestureAnchorY).coerceAtLeast(viewH)
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val safePrevSpan = lastSpan.coerceAtLeast(10f)
                            val safeSpan = span.coerceAtLeast(10f)
                            val scaleFactor = if (!pinchZoomUnlocked) {
                                if (abs(safeSpan - pinchLockBaseSpan) >= PINCH_UNLOCK_SLOP_PX) {
                                    pinchZoomUnlocked = true
                                    1f
                                } else {
                                    1f
                                }
                            } else {
                                (safeSpan / safePrevSpan).coerceIn(0.75f, 1.35f)
                            }
                            val panDx = fx - lastFocusX
                            val panDy = fy - lastFocusY
                            lastFocusX = fx
                            lastFocusY = fy
                            lastSpan = safeSpan

                            activeViewport = activeViewport.zoomAndPan(
                                scaleFactor = scaleFactor,
                                focusX = fx,
                                focusY = fy - paneTopY,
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
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        val absDx = abs(dx)
                        val absDy = abs(dy)
                        val tapDist = hypot(dx, dy)
                        if (tapDist <= SINGLE_TAP_SLOP_PX && (now - multiTapStartTime) <= SINGLE_TAP_MAX_DURATION_MS) {
                            callbacks.onSingleFingerTap(event.x, event.y)
                        } else {
                            val (viewW, _, _) = callbacks.getPaneBounds(downY)
                            val vp = callbacks.getViewport(downY)
                            if (!vp.isScaled && viewW > 0f) {
                                // Deliberate nearly edge-to-edge horizontal swipe (>= 45% screen width)
                                if (absDx >= viewW * SWIPE_WIDTH_FRACTION && absDx > absDy * SWIPE_HORIZONTAL_RATIO) {
                                    if (dx < 0f) {
                                        callbacks.onSwipeNextPage(downY)
                                    } else {
                                        callbacks.onSwipePrevPage(downY)
                                    }
                                }
                            }
                        }
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        if (bouncedTwoFingerDoubleTap) {
                            lastMultiTapFingers = 0
                            lastMultiTapEndTime = 0L
                            callbacks.onTwoFingerDoubleTap(multiTapStartFocusY)
                        } else {
                            val tapDuration = now - multiTapStartTime
                            if (tapDuration <= MULTI_TAP_MAX_DURATION_MS && multiTapPeakFingers in 2..3) {
                                val gapSincePrevTap = multiTapStartTime - lastMultiTapEndTime
                                if (lastMultiTapFingers == multiTapPeakFingers &&
                                    gapSincePrevTap in 0L..DOUBLE_TAP_GAP_MS
                                ) {
                                    val fingers = multiTapPeakFingers
                                    lastMultiTapFingers = 0
                                    lastMultiTapEndTime = 0L
                                    if (fingers == 2) {
                                        callbacks.onTwoFingerDoubleTap(multiTapStartFocusY)
                                    } else if (fingers == 3) {
                                        callbacks.onThreeFingerDoubleTap(multiTapStartFocusY)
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
        private const val MULTI_TAP_SLOP_PX = 64f
        private const val PINCH_SLOP_PX = 54f
        private const val PINCH_UNLOCK_SLOP_PX = 42f
        private const val MULTI_TAP_MAX_DURATION_MS = 420L
        private const val DOUBLE_TAP_GAP_MS = 560L
        private const val SWIPE_WIDTH_FRACTION = 0.45f
        private const val SWIPE_HORIZONTAL_RATIO = 2.1f
        private const val SINGLE_TAP_SLOP_PX = 32f
        private const val SINGLE_TAP_MAX_DURATION_MS = 360L
    }
}
