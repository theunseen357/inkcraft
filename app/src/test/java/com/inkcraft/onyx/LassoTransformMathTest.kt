package com.inkcraft.onyx

import com.inkcraft.onyx.model.LassoTransformMath
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sqrt

class LassoTransformMathTest {

    @Test
    fun rotatePoint90And180ClockwiseExact() {
        val (rx90, ry90) = LassoTransformMath.rotatePoint(110f, 100f, 100f, 100f, 90f)
        assertEquals(100f, rx90, 0.01f)
        assertEquals(110f, ry90, 0.01f)

        val (rx180, ry180) = LassoTransformMath.rotatePoint(110f, 120f, 100f, 100f, 180f)
        assertEquals(90f, rx180, 0.01f)
        assertEquals(80f, ry180, 0.01f)

        val (rxNeg90, ryNeg90) = LassoTransformMath.rotatePoint(110f, 100f, 100f, 100f, -90f)
        assertEquals(100f, rxNeg90, 0.01f)
        assertEquals(90f, ryNeg90, 0.01f)
    }

    @Test
    fun flipPointHorizontalAndVerticalExact() {
        val (fx, fy) = LassoTransformMath.flipPointHorizontal(130f, 240f, 100f)
        assertEquals(70f, fx, 0.001f)
        assertEquals(240f, fy, 0.001f)

        val (vx, vy) = LassoTransformMath.flipPointVertical(130f, 240f, 200f)
        assertEquals(130f, vx, 0.001f)
        assertEquals(160f, vy, 0.001f)
    }

    @Test
    fun snapRotationAngleSnapsNearCardinalsAndPreservesFreeAngles() {
        assertEquals(0f, LassoTransformMath.snapRotationAngle(3.5f), 0.001f)
        assertEquals(0f, LassoTransformMath.snapRotationAngle(-4.9f), 0.001f)
        assertEquals(90f, LassoTransformMath.snapRotationAngle(87f), 0.001f)
        assertEquals(-90f, LassoTransformMath.snapRotationAngle(-93f), 0.001f)
        assertEquals(180f, LassoTransformMath.snapRotationAngle(177f), 0.001f)
        assertEquals(180f, LassoTransformMath.snapRotationAngle(-178f), 0.001f)
        assertEquals(37f, LassoTransformMath.snapRotationAngle(37f), 0.001f)
        assertEquals(-45f, LassoTransformMath.snapRotationAngle(315f), 0.001f)
    }

    @Test
    fun rotatedImageBoundsSwapAt90AndExpandAt45WithoutDistortion() {
        val r90 = LassoTransformMath.computeRotatedImageBounds(
            imgLeft = 100f,
            imgTop = 200f,
            imgWidth = 300f,
            imgHeight = 120f,
            groupPivotX = 250f,
            groupPivotY = 260f,
            angleDeg = 90f,
        )
        assertEquals(120f, r90.width, 0.05f)
        assertEquals(300f, r90.height, 0.05f)
        assertEquals(250f, r90.centerX, 0.05f)
        assertEquals(260f, r90.centerY, 0.05f)

        val r45 = LassoTransformMath.computeRotatedImageBounds(
            imgLeft = 0f,
            imgTop = 0f,
            imgWidth = 100f,
            imgHeight = 100f,
            groupPivotX = 50f,
            groupPivotY = 50f,
            angleDeg = 45f,
        )
        val diag = 100f * sqrt(2f)
        assertEquals(diag, r45.width, 0.1f)
        assertEquals(diag, r45.height, 0.1f)
    }

    @Test
    fun flippedImageBoundsMirrorAroundGroupCenter() {
        val flippedH = LassoTransformMath.computeFlippedImageBounds(
            imgLeft = 100f,
            imgTop = 200f,
            imgWidth = 100f,
            imgHeight = 80f,
            groupCenterX = 300f,
            groupCenterY = 240f,
            horizontal = true,
        )
        // Original center = 150 -> mirrored across 300 = 450 -> left = 400, right = 500
        assertEquals(400f, flippedH.left, 0.01f)
        assertEquals(500f, flippedH.right, 0.01f)
        assertEquals(200f, flippedH.top, 0.01f)
        assertEquals(280f, flippedH.bottom, 0.01f)

        val flippedV = LassoTransformMath.computeFlippedImageBounds(
            imgLeft = 100f,
            imgTop = 200f,
            imgWidth = 100f,
            imgHeight = 80f,
            groupCenterX = 150f,
            groupCenterY = 400f,
            horizontal = false,
        )
        // Original centerY = 240 -> mirrored across 400 = 560 -> top = 520, bottom = 600
        assertEquals(100f, flippedV.left, 0.01f)
        assertEquals(520f, flippedV.top, 0.01f)
        assertEquals(600f, flippedV.bottom, 0.01f)
    }
}
