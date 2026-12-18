package com.inkcraft.onyx

import com.inkcraft.onyx.pen.data.StrokeColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokeColorTest {

    @Test
    fun yellowMarkerDarkensForMonochromeEinkWhilePreservingTrueRgb() {
        val yellow = StrokeColor.YELLOW.value
        assertEquals(0xFFFFEB3B.toInt(), yellow)

        val einkMarker = StrokeColor.toEinkDisplayColor(yellow, true)
        val r = (einkMarker shr 16) and 0xFF
        val g = (einkMarker shr 8) and 0xFF
        val b = einkMarker and 0xFF
        // Must be clearly visible medium gray on Carta 1200 E-Ink (far darker than luminance ~224)
        assertEquals(r, g)
        assertEquals(g, b)
        assertTrue("Expected darkened E-Ink gray in 135..165, got $r", r in 135..165)

        // Non-marker normal pens keep exact color
        assertEquals(yellow, StrokeColor.toEinkDisplayColor(yellow, false))
    }

    @Test
    fun whiteAndGrayscaleMarkersKeepExplicitShade() {
        assertEquals(StrokeColor.WHITE.value, StrokeColor.toEinkDisplayColor(StrokeColor.WHITE.value, true))
        assertEquals(StrokeColor.BLACK.value, StrokeColor.toEinkDisplayColor(StrokeColor.BLACK.value, true))
        assertEquals(StrokeColor.DARK_GRAY.value, StrokeColor.toEinkDisplayColor(StrokeColor.DARK_GRAY.value, true))
    }

    @Test
    fun paletteContainsSixteenBooxColors() {
        assertEquals(16, StrokeColor.values().size)
        assertEquals("#FFFFEB3B", StrokeColor.formatHex(StrokeColor.YELLOW.value))
    }
}
