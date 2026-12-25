package ai.blizi.core.common

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbScanTest {
    @Test
    fun radiusAndBandUseFractionsOfTheOrbBox() {
        assertEquals(94f, OrbScan.radius(200f), 0.0001f)
        assertEquals(32f, OrbScan.bandHeight(200f), 0.0001f)
        assertTrue(OrbScan.RADIUS_FRACTION < 0.5f) // strictly inside the square box
    }

    @Test
    fun edgeAlphaIsFullInsideTheDiscAndFadesToZeroAtTheRim() {
        assertEquals(1f, OrbScan.edgeAlpha(0f), 0f)
        assertEquals(1f, OrbScan.edgeAlpha(0.5f), 0f)
        assertEquals(1f, OrbScan.edgeAlpha(OrbScan.EDGE_SOLID_FRACTION), 0f)
        assertEquals(0f, OrbScan.edgeAlpha(1f), 0f)
        assertEquals(0f, OrbScan.edgeAlpha(1.4f), 0f)
        assertTrue(OrbScan.edgeAlpha(0.88f) in 0.05f..0.95f)

        var previous = 1f
        for (step in 1..40) {
            val fraction = OrbScan.EDGE_SOLID_FRACTION + (1f - OrbScan.EDGE_SOLID_FRACTION) * step / 40f
            val alpha = OrbScan.edgeAlpha(fraction)
            assertTrue("alpha must not rise towards the rim at $fraction", alpha <= previous + 0.00001f)
            assertTrue(alpha in 0f..1f)
            previous = alpha
        }
    }

    @Test
    fun halfChordFollowsTheCircleAndStaysInsideTheBox() {
        val radius = 100f
        assertEquals(radius, OrbScan.halfChord(radius, 0f), 0.001f)
        assertEquals(0f, OrbScan.halfChord(radius, radius), 0f)
        assertEquals(0f, OrbScan.halfChord(radius, -radius), 0f)
        assertEquals(0f, OrbScan.halfChord(radius, radius * 1.5f), 0f)
        assertEquals(OrbScan.halfChord(radius, 40f), OrbScan.halfChord(radius, -40f), 0.001f)
        // dy = 40: half-chord is sqrt(100^2 - 40^2) = 91.6515...
        assertEquals(91.6515f, OrbScan.halfChord(radius, 40f), 0.001f)
        // Monotonic decrease from centre to rim.
        var last = radius
        for (dy in 0..100 step 10) {
            val chord = OrbScan.halfChord(radius, dy.toFloat())
            assertTrue(chord <= last + 0.001f)
            assertTrue(chord <= radius)
            last = chord
        }
        // Every point on the chord lies within the circle.
        for (dy in listOf(0f, 25f, 60f, 90f)) {
            val chord = OrbScan.halfChord(radius, dy)
            assertTrue(chord * chord + dy * dy <= radius * radius + 0.01f)
            assertTrue(abs(dy) <= radius)
        }
    }
}
