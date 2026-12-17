package com.inkcraft.onyx.model

import android.graphics.RectF

/**
 * Pure viewport transform math for 1x–4x zoom and pan.
 * Page Space (0..pageW, 0..pageH) <-> Screen Space (0..viewW, 0..viewH):
 *   screen = page * scale + offset
 *   page   = (screen - offset) / scale
 */
data class ViewportState(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val isZoomed: Boolean
        get() = scale > 1.005f || offsetX != 0f || offsetY != 0f

    fun screenToPageX(sx: Float): Float = (sx - offsetX) / scale
    fun screenToPageY(sy: Float): Float = (sy - offsetY) / scale

    fun pageToScreenX(px: Float): Float = px * scale + offsetX
    fun pageToScreenY(py: Float): Float = py * scale + offsetY

    fun pageRectToScreen(pageRect: RectF): RectF {
        return RectF(
            pageToScreenX(pageRect.left),
            pageToScreenY(pageRect.top),
            pageToScreenX(pageRect.right),
            pageToScreenY(pageRect.bottom),
        )
    }

    fun clamped(viewW: Float, viewH: Float): ViewportState {
        val s = scale.coerceIn(MIN_SCALE, MAX_SCALE)
        if (s <= 1.005f || viewW <= 0f || viewH <= 0f) {
            return IDENTITY
        }
        val minOx = viewW - viewW * s
        val minOy = viewH - viewH * s
        return ViewportState(
            scale = s,
            offsetX = offsetX.coerceIn(minOx, 0f),
            offsetY = offsetY.coerceIn(minOy, 0f),
        )
    }

    fun zoomAndPan(
        scaleFactor: Float,
        focusX: Float,
        focusY: Float,
        panDx: Float,
        panDy: Float,
        viewW: Float,
        viewH: Float,
    ): ViewportState {
        val newScale = (scale * scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        val pageFocusX = screenToPageX(focusX)
        val pageFocusY = screenToPageY(focusY)
        val rawOx = focusX - pageFocusX * newScale + panDx
        val rawOy = focusY - pageFocusY * newScale + panDy
        return ViewportState(newScale, rawOx, rawOy).clamped(viewW, viewH)
    }

    companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 4.0f
        val IDENTITY = ViewportState(1f, 0f, 0f)
    }
}
