package com.inkcraft.onyx.model

import com.inkcraft.onyx.pen.data.ShapeFactory
import com.inkcraft.onyx.pen.shape.Shape

/**
 * Enforces Highlighter-Behind-Ink layer ordering (like GoodNotes / Notability):
 * Marker/Highlighter strokes always render FIRST underneath crisp black/colored pen strokes,
 * so highlighting over equations or text never dims or washes out the ink on E-Ink or PDF export.
 */
object ShapeLayerOrder {

    @JvmStatic
    fun isHighlighter(shapeType: Int): Boolean {
        return shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
    }

    @JvmStatic
    fun isHighlighter(shape: Shape?): Boolean {
        return shape != null && isHighlighter(shape.shapeType)
    }

    /**
     * Returns [shapes] partitioned stably into [highlighters..., regularPens...].
     * Fast-paths with zero allocations when all shapes are already in a single layer.
     */
    @JvmStatic
    fun orderedForRender(shapes: List<Shape>): List<Shape> {
        if (shapes.size <= 1) return shapes
        var hasMarker = false
        var hasRegular = false
        for (s in shapes) {
            if (isHighlighter(s)) {
                hasMarker = true
            } else {
                hasRegular = true
            }
            if (hasMarker && hasRegular) break
        }
        if (!hasMarker || !hasRegular) return shapes

        val out = ArrayList<Shape>(shapes.size)
        for (s in shapes) {
            if (isHighlighter(s)) out.add(s)
        }
        for (s in shapes) {
            if (!isHighlighter(s)) out.add(s)
        }
        return out
    }

    /** Pure shape-type ordering helper for fast JVM unit tests. */
    @JvmStatic
    fun orderShapeTypes(types: List<Int>): List<Int> {
        if (types.size <= 1) return types
        val markers = ArrayList<Int>(types.size)
        val regular = ArrayList<Int>(types.size)
        for (t in types) {
            if (isHighlighter(t)) markers.add(t) else regular.add(t)
        }
        markers.addAll(regular)
        return markers
    }
}
