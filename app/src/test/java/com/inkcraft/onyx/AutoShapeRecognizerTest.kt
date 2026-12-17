package com.inkcraft.onyx

import com.inkcraft.onyx.model.AutoShapeRecognizer
import com.inkcraft.onyx.model.AutoShapeRecognizer.Pt
import com.inkcraft.onyx.model.AutoShapeRecognizer.RecognizedKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AutoShapeRecognizerTest {

    @Test
    fun recognizesHorizontalLineAndSnapsFlat() {
        // Slightly tilted 3-degree line + trailing dwell jitter at the end
        val pts = mutableListOf<Pt>()
        for (i in 0..30) {
            val t = i / 30f
            val x = 100f + t * 400f
            val y = 200f + t * 18f + sin(i.toDouble()).toFloat() * 3f
            pts += Pt(x, y)
        }
        repeat(8) { pts += Pt(500f, 218f) }

        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.LINE, res!!.kind)
        // Snapped perfectly horizontal (same y start & end)
        assertEquals(res.points.first().y, res.points.last().y, 0.01f)
    }

    @Test
    fun recognizesVerticalLineAndSnapsStraight() {
        val pts = (0..25).map { i ->
            val t = i / 25f
            Pt(300f + t * 10f, 100f + t * 350f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.LINE, res!!.kind)
        assertEquals(res.points.first().x, res.points.last().x, 0.01f)
    }

    @Test
    fun recognizesDiagonalLineWithoutForcingOrthogonal() {
        val pts = (0..30).map { i ->
            val t = i / 30f
            Pt(100f + t * 300f, 100f + t * 250f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.LINE, res!!.kind)
        assertTrue(abs(res.points.last().x - res.points.first().x) > 250f)
        assertTrue(abs(res.points.last().y - res.points.first().y) > 200f)
    }

    @Test
    fun recognizesPerfectAndHandDrawnCircle() {
        val pts = (0..64).map { i ->
            val angle = 2.0 * PI * i / 64.0
            val jitter = sin(i * 3.0).toFloat() * 4f
            Pt(
                400f + (120f + jitter) * cos(angle).toFloat(),
                400f + (116f + jitter) * sin(angle).toFloat(),
            )
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.CIRCLE, res!!.kind)
        assertTrue(res.points.size >= 60)
    }

    @Test
    fun recognizesEllipse() {
        val pts = (0..64).map { i ->
            val angle = 2.0 * PI * i / 64.0
            Pt(
                500f + 220f * cos(angle).toFloat(),
                300f + 100f * sin(angle).toFloat(),
            )
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ELLIPSE, res!!.kind)
    }

    @Test
    fun recognizesSquare() {
        val pts = sampleBox(200f, 200f, 420f, 412f)
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.SQUARE, res!!.kind)
        val xs = res.points.map { it.x }
        val ys = res.points.map { it.y }
        assertEquals(xs.max() - xs.min(), ys.max() - ys.min(), 0.5f)
    }

    @Test
    fun recognizesRectangle() {
        val pts = sampleBox(100f, 150f, 520f, 340f)
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.RECTANGLE, res!!.kind)
    }

    @Test
    fun rejectsWavyHandwritingScribble() {
        val pts = (0..50).map { i ->
            Pt(100f + i * 8f, 300f + sin(i * 0.7).toFloat() * 65f)
        }
        assertNull(AutoShapeRecognizer.recognize(pts))
    }

    @Test
    fun recognizesLiveCircleSnapshotWithHeavyTrailingDwellJitter() {
        val pts = mutableListOf<Pt>()
        for (i in 0..60) {
            val angle = 2.0 * PI * i / 60.0
            pts += Pt(500f + 130f * cos(angle).toFloat(), 500f + 130f * sin(angle).toFloat())
        }
        // Simulate pen resting motionless on screen for 600ms generating 25 jitter samples
        repeat(25) { i ->
            pts += Pt(630f + (i % 3) * 1.0f, 500f + ((i + 1) % 3) * 1.0f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.CIRCLE, res!!.kind)
    }

    private fun sampleBox(l: Float, t: Float, r: Float, b: Float): List<Pt> {
        val out = mutableListOf<Pt>()
        fun edge(x1: Float, y1: Float, x2: Float, y2: Float) {
            for (i in 0..14) {
                val f = i / 14f
                val wobble = sin(i.toDouble()).toFloat() * 2.5f
                out += Pt(x1 + (x2 - x1) * f + wobble, y1 + (y2 - y1) * f + wobble)
            }
        }
        edge(l, t, r, t)
        edge(r, t, r, b)
        edge(r, b, l, b)
        edge(l, b, l, t)
        return out
    }
}
