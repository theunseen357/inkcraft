package com.inkcraft.onyx

import com.inkcraft.onyx.model.AutoShapeRecognizer
import com.inkcraft.onyx.model.ContinuousPageMapper
import com.inkcraft.onyx.model.NotebookScrollMode
import com.inkcraft.onyx.model.StudyTapeRenderer
import com.inkcraft.onyx.model.TemplateRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InkCraftV09FeaturesTest {

    @Test
    fun gridLayoutIsCenteredWithCompleteClosedSquaresAndZeroRightOrBottomClipping() {
        val w = 1860
        val h = 2480
        val steps = floatArrayOf(w / 24f, w / 30f, w / 38f)
        for (step in steps) {
            val g = TemplateRenderer.computeGridLayout(w, h, step)
            assertTrue(g.cols >= 20)
            assertTrue(g.rows >= 28)
            // Exact integer-cell width & height -> no dangling half-squares!
            assertEquals(g.cols * g.step, g.right - g.left, 0.01f)
            assertEquals(g.rows * g.step, g.bottom - g.top, 0.01f)
            // Symmetrical margins inside bounds
            assertEquals(g.left, w - g.right, 0.05f)
            assertEquals(g.top, h - g.bottom, 0.05f)
            assertTrue(g.left > 0f && g.right < w)
            assertTrue(g.top > 0f && g.bottom < h)
        }
    }

    @Test
    fun interactiveAutoShapeSnapsLineHorizontalVerticalAndResizesShapes() {
        val baseLine = AutoShapeRecognizer.InteractiveShapeState(
            kind = AutoShapeRecognizer.RecognizedKind.LINE,
            anchorX = 100f,
            anchorY = 200f,
            endX = 300f,
            endY = 200f,
            rx = 0f,
            ry = 0f,
            baseRx = 0f,
            baseRy = 0f,
            initialTipDist = 200f,
            snapOrientation = AutoShapeRecognizer.SnapOrientation.HORIZONTAL,
            medianPressure = 0.5f,
            baseSize = 1f,
            baseTimestamp = 1000L,
        )

        // Slight tilt (~2.3 deg) snaps HORIZONTAL cleanly
        val snappedH = AutoShapeRecognizer.updateInteractiveTip(baseLine, 400f, 212f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.HORIZONTAL, snappedH.snapOrientation)
        assertEquals(200f, snappedH.endY, 0.001f)
        assertEquals(400f, snappedH.endX, 0.001f)

        // Near vertical (~88 deg) snaps VERTICAL cleanly
        val snappedV = AutoShapeRecognizer.updateInteractiveTip(baseLine, 108f, 520f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.VERTICAL, snappedV.snapOrientation)
        assertEquals(100f, snappedV.endX, 0.001f)
        assertEquals(520f, snappedV.endY, 0.001f)

        // Diagonal 45 deg stays free
        val diag = AutoShapeRecognizer.updateInteractiveTip(baseLine, 300f, 400f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.NONE, diag.snapOrientation)
        assertEquals(300f, diag.endX, 0.001f)
        assertEquals(400f, diag.endY, 0.001f)

        // Box scales proportionally as stylus drags outward from center
        val baseBox = AutoShapeRecognizer.InteractiveShapeState(
            kind = AutoShapeRecognizer.RecognizedKind.RECTANGLE,
            anchorX = 500f,
            anchorY = 500f,
            endX = 600f,
            endY = 500f,
            rx = 100f,
            ry = 60f,
            baseRx = 100f,
            baseRy = 60f,
            initialTipDist = 100f,
            snapOrientation = AutoShapeRecognizer.SnapOrientation.NONE,
            medianPressure = 0.5f,
            baseSize = 1f,
            baseTimestamp = 1000L,
        )
        val grown = AutoShapeRecognizer.updateInteractiveTip(baseBox, 700f, 500f)
        assertEquals(200f, grown.rx, 0.1f)
        assertEquals(120f, grown.ry, 0.1f)
    }

    @Test
    fun studyTapeExpandsThinHorizontalSwipeAndHitTestsCleanly() {
        val tape = StudyTapeRenderer.createFromSwipeBounds("page_1", 120f, 300f, 420f, 306f)
        assertFalse(tape.revealed)
        assertTrue(tape.height >= 44f)
        assertTrue(tape.width >= 300f)
        assertTrue(tape.containsPagePoint(250f, 303f))
        assertFalse(tape.containsPagePoint(250f, 420f))
    }

    @Test
    fun continuousA4PageMapperRoutesAndAutoAppendsCleanly() {
        assertEquals(NotebookScrollMode.PAGED, NotebookScrollMode.fromId("unknown"))
        assertEquals(NotebookScrollMode.CONTINUOUS, NotebookScrollMode.fromId("continuous"))

        val a4H = 2480
        assertEquals(0, ContinuousPageMapper.pageIndexForVirtualY(1200f, a4H, 4))
        assertEquals(1, ContinuousPageMapper.pageIndexForVirtualY(2500f, a4H, 4))
        assertEquals(3, ContinuousPageMapper.pageIndexForVirtualY(99999f, a4H, 4))

        val virtualY = ContinuousPageMapper.localToVirtualY(410f, 2, a4H)
        assertEquals(5370f, virtualY, 0.01f)
        assertEquals(410f, ContinuousPageMapper.virtualToLocalY(virtualY, 2, a4H), 0.01f)

        assertFalse(ContinuousPageMapper.shouldAutoAppendNextPage(2480f * 2.4f, a4H, 3))
        assertTrue(ContinuousPageMapper.shouldAutoAppendNextPage(2480f * 2.75f, a4H, 3))

        val winMid = ContinuousPageMapper.computeSlidingSnapshotWindow(5, 20, 1)
        assertEquals(4, winMid[0])
        assertEquals(6, winMid[1])

        val winStart = ContinuousPageMapper.computeSlidingSnapshotWindow(0, 20, 1)
        assertEquals(0, winStart[0])
        assertEquals(1, winStart[1])
    }
}
