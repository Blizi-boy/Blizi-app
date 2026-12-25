package ai.blizi.core.common

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure geometry for the orb's scan-line overlay. The lines and moving band are clipped to the
 * orb disc and then faded out towards the rim with a radial mask, so the effect follows the
 * circle with soft edges and never reveals the square bounds of the orb layer.
 */
object OrbScan {
    /** Radius of the visible orb disc as a fraction of the square orb box side (matches the dial artwork). */
    const val RADIUS_FRACTION = 0.47f

    /** Inside this fraction of the radius the scan effect keeps full strength... */
    const val EDGE_SOLID_FRACTION = 0.76f

    /** Height of the moving scan band as a fraction of the orb box side. */
    const val BAND_HEIGHT_FRACTION = 0.16f

    /** Number of gradient stops used to sample the smooth edge fade. */
    const val EDGE_MASK_STEPS = 4

    fun radius(orbBoxSide: Float): Float = orbBoxSide * RADIUS_FRACTION

    fun bandHeight(orbBoxSide: Float): Float = orbBoxSide * BAND_HEIGHT_FRACTION

    /**
     * Multiplier for the scan effect at a distance of [radiusFraction] x radius from the centre:
     * 1 up to [EDGE_SOLID_FRACTION], then a smoothstep fade to 0 at the rim, 0 beyond it.
     */
    fun edgeAlpha(radiusFraction: Float): Float {
        if (radiusFraction <= EDGE_SOLID_FRACTION) return 1f
        if (radiusFraction >= 1f) return 0f
        val t = (radiusFraction - EDGE_SOLID_FRACTION) / (1f - EDGE_SOLID_FRACTION)
        return 1f - (t * t * (3f - 2f * t))
    }

    /**
     * Half-width of a circle of [radius] at vertical offset [dyPx] from the centre, in pixels.
     * Returns 0 at or beyond the rim, so callers can test whether a scan row is inside the disc.
     */
    fun halfChord(radius: Float, dyPx: Float): Float {
        if (radius <= 0f) return 0f
        val d = abs(dyPx)
        if (d >= radius) return 0f
        return sqrt(radius * radius - d * d)
    }
}
