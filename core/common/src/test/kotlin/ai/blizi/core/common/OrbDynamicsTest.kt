package ai.blizi.core.common

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbDynamicsTest {

    @Test
    fun cycleVisitsEveryModeAndReturnsToIdle() {
        val seen = mutableListOf<BliziMode>()
        var mode = BliziMode.IDLE
        repeat(BliziMode.entries.size) {
            seen += mode
            mode = mode.next()
        }
        assertEquals(
            listOf(
                BliziMode.IDLE,
                BliziMode.LISTENING,
                BliziMode.THINKING,
                BliziMode.SPEAKING,
                BliziMode.EXECUTING,
                BliziMode.ERROR,
            ),
            seen,
        )
        assertEquals(BliziMode.IDLE, mode)
    }

    @Test
    fun everyModeHasADistinctDialAngleAtTheSameMoment() {
        val t = 3.25f
        val angles = BliziMode.entries.map { OrbDynamics.dialAngleDeg(it, t) }
        assertEquals(angles.size, angles.distinct().size)
    }

    @Test
    fun thinkingSpinsMuchFasterThanIdleAndListeningSpinsFasterThanIdle() {
        val t = 3f
        assertTrue(abs(OrbDynamics.dialAngleDeg(BliziMode.THINKING, t)) > abs(OrbDynamics.dialAngleDeg(BliziMode.IDLE, t)) * 5f)
        assertTrue(abs(OrbDynamics.arcAngleDeg(BliziMode.THINKING, t)) > abs(OrbDynamics.arcAngleDeg(BliziMode.IDLE, t)) * 5f)
        assertTrue(abs(OrbDynamics.arcAngleDeg(BliziMode.LISTENING, t)) > abs(OrbDynamics.arcAngleDeg(BliziMode.IDLE, t)) * 2f)
        // Dial and arc counter-rotate in calm modes.
        assertTrue(OrbDynamics.dialAngleDeg(BliziMode.IDLE, t) > 0f)
        assertTrue(OrbDynamics.arcAngleDeg(BliziMode.IDLE, t) < 0f)
    }

    @Test
    fun executingRotationIsSteppedAndMechanical() {
        // 27 deg/s quantised to 2 deg steps: 27.0 and 27.54 share a step, 28.89 is the next one.
        assertEquals(
            OrbDynamics.dialAngleDeg(BliziMode.EXECUTING, 1.00f),
            OrbDynamics.dialAngleDeg(BliziMode.EXECUTING, 1.02f),
        )
        assertNotEquals(
            OrbDynamics.dialAngleDeg(BliziMode.EXECUTING, 1.00f),
            OrbDynamics.dialAngleDeg(BliziMode.EXECUTING, 1.07f),
        )
        // Arc layer is stepped too.
        assertEquals(
            OrbDynamics.arcAngleDeg(BliziMode.EXECUTING, 0.90f),
            OrbDynamics.arcAngleDeg(BliziMode.EXECUTING, 0.91f),
        )
        assertNotEquals(
            OrbDynamics.arcAngleDeg(BliziMode.EXECUTING, 0.90f),
            OrbDynamics.arcAngleDeg(BliziMode.EXECUTING, 0.99f),
        )
        // Not stepped in thinking.
        assertNotEquals(
            OrbDynamics.dialAngleDeg(BliziMode.THINKING, 1.00f),
            OrbDynamics.dialAngleDeg(BliziMode.THINKING, 1.02f),
        )
    }

    @Test
    fun errorRingsAreAlmostStalledComparedWithActiveModes() {
        for (t in listOf(0.5f, 1.7f, 5f, 12.3f)) {
            val dial = OrbDynamics.dialAngleDeg(BliziMode.ERROR, t)
            val arc = OrbDynamics.arcAngleDeg(BliziMode.ERROR, t)
            assertTrue("error dial must stay near rest: $dial", abs(dial) < 2f)
            assertTrue("error arc must stay near rest: $arc", abs(arc) < 2f)
        }
    }

    @Test
    fun breathingStaysWithinASubtleRangeAndStatesDifferInAmplitude() {
        for (mode in BliziMode.entries) {
            for (step in 0..200) {
                val scale = OrbDynamics.clusterScale(mode, step * 0.05f, 0f)
                assertTrue("$mode scale $scale out of range", scale in 0.96f..1.04f)
            }
        }
        // Listening breathes more than idle at the same point of its cycle.
        val idleAmp = OrbDynamics.clusterScale(BliziMode.IDLE, 3.6f / 4f) - OrbDynamics.clusterScale(BliziMode.IDLE, 3.6f / 2f)
        val listeningAmp = OrbDynamics.clusterScale(BliziMode.LISTENING, 1.5f / 4f) - OrbDynamics.clusterScale(BliziMode.LISTENING, 1.5f / 2f)
        assertTrue(listeningAmp > idleAmp * 1.5f)
    }

    @Test
    fun speakingScaleAndGlowFollowTheAudioLevelWhileOtherModesIgnoreIt() {
        val t = 0.8f
        val quiet = OrbDynamics.clusterScale(BliziMode.SPEAKING, t, 0f)
        val loud = OrbDynamics.clusterScale(BliziMode.SPEAKING, t, 1f)
        assertEquals(0.055f, loud - quiet, 0.0001f)

        assertEquals(
            OrbDynamics.clusterScale(BliziMode.IDLE, t, 0f),
            OrbDynamics.clusterScale(BliziMode.IDLE, t, 1f),
        )

        val quietGlow = OrbDynamics.glowStrength(BliziMode.SPEAKING, t, 0.05f)
        val midGlow = OrbDynamics.glowStrength(BliziMode.SPEAKING, t, 0.5f)
        val loudGlow = OrbDynamics.glowStrength(BliziMode.SPEAKING, t, 0.95f)
        assertTrue(loudGlow > midGlow && midGlow > quietGlow)
        assertTrue(loudGlow > quietGlow + 0.45f)
        assertEquals(
            OrbDynamics.glowStrength(BliziMode.LISTENING, t, 0.1f),
            OrbDynamics.glowStrength(BliziMode.LISTENING, t, 0.9f),
        )
    }

    @Test
    fun glowAndParticleAndScanParametersDifferAcrossStates() {
        val t = 1.1f
        val glows = BliziMode.entries.map { OrbDynamics.glowStrength(it, t) }
        assertTrue(glows.distinct().size == BliziMode.entries.size)
        val particles = BliziMode.entries.map { OrbDynamics.particleAlpha(it) to OrbDynamics.particleSpeed(it) }
        assertTrue(particles.distinct().size == BliziMode.entries.size)
        val scans = BliziMode.entries.map { OrbDynamics.scanAlpha(it) to OrbDynamics.scanPeriod(it) }
        assertTrue(scans.distinct().size == BliziMode.entries.size)
        for (mode in BliziMode.entries) {
            for (step in 0..50) {
                val p = OrbDynamics.scanPosition(mode, step * 0.31f)
                assertTrue("scan position $p", p >= 0f && p < 1f)
            }
        }
    }

    @Test
    fun listeningRipplesExistOnlyWhileListening() {
        assertEquals(0f, OrbDynamics.rippleProgress(BliziMode.LISTENING, 0f, 0)!!, 0.0001f)
        assertTrue(OrbDynamics.rippleProgress(BliziMode.LISTENING, 3.3f, 1, 3)!! > 0.5f)
        assertNull(OrbDynamics.rippleProgress(BliziMode.IDLE, 1f, 0))
        assertNull(OrbDynamics.rippleProgress(BliziMode.SPEAKING, 1f, 0))
    }

    @Test
    fun sweepAndProgressOverlaysBelongOnlyToThinkingAndExecuting() {
        assertNotNull(OrbDynamics.sweepDegrees(BliziMode.THINKING, 0.4f))
        assertNull(OrbDynamics.sweepDegrees(BliziMode.IDLE, 0.4f))
        assertNull(OrbDynamics.sweepDegrees(BliziMode.SPEAKING, 0.4f))
        val sweepA = OrbDynamics.sweepDegrees(BliziMode.THINKING, 0.4f)!!
        val sweepB = OrbDynamics.sweepDegrees(BliziMode.THINKING, 0.6f)!!
        assertTrue(sweepA >= 0f && sweepA < 360f && sweepB >= 0f && sweepB < 360f)

        assertNotNull(OrbDynamics.progressStartDeg(BliziMode.EXECUTING, 0.3f))
        assertNull(OrbDynamics.progressStartDeg(BliziMode.THINKING, 0.3f))
        assertNull(OrbDynamics.progressStartDeg(BliziMode.IDLE, 0.3f))
    }

    @Test
    fun audioBarsCollapseInSilenceAndScaleWithLevel() {
        for (i in 0 until 40) {
            assertEquals(0f, OrbDynamics.audioBarLevel(i, 40, 1.3f, 0f), 0.0001f)
            val l = OrbDynamics.audioBarLevel(i, 40, 1.3f, 0.15f)
            val m = OrbDynamics.audioBarLevel(i, 40, 1.3f, 0.55f)
            val h = OrbDynamics.audioBarLevel(i, 40, 1.3f, 0.95f)
            assertTrue("bar $i: $l <= $m <= $h", l <= m + 0.0001f && m <= h + 0.0001f)
            assertTrue(h in 0f..1f)
        }
        val bars = (0 until 40).map { OrbDynamics.audioBarLevel(it, 40, 2.0f, 1f) }
        assertTrue(bars.max() > 0.85f)
        assertTrue(bars.min() < 0.65f)
        // Negative / oversized levels are clamped.
        assertEquals(
            OrbDynamics.audioBarLevel(3, 40, 1f, 1f),
            OrbDynamics.audioBarLevel(3, 40, 1f, 5f),
        )
        assertEquals(0f, OrbDynamics.audioBarLevel(3, 40, 1f, -2f), 0.0001f)
    }

    @Test
    fun previewLevelIsBoundedAndSpeechLike() {
        val samples = (0 until 330).map { OrbDynamics.previewLevel(it * 0.1f) }
        assertTrue(samples.all { it in 0f..1f })
        assertTrue("needs loud syllables", samples.max() > 0.55f)
        assertTrue("needs pauses", samples.min() < 0.05f)
        // Not a constant or a simple sine: plenty of variation.
        val mean = samples.average().toFloat()
        val variance = samples.map { (it - mean) * (it - mean) }.average().toFloat()
        assertTrue("variance $variance", variance > 0.02f)
    }

    @Test
    fun smoothingAttacksFasterThanItReleasesAndClamps() {
        val attacked = OrbDynamics.smoothLevel(0.2f, 0.8f)
        val released = OrbDynamics.smoothLevel(0.8f, 0.2f)
        assertTrue(attacked - 0.2f > 0.8f - released)
        assertEquals(0f, OrbDynamics.smoothLevel(0f, -3f), 0f)
        assertEquals(1f, OrbDynamics.smoothLevel(1f, 3f), 0f)
        assertEquals(0f, OrbDynamics.smoothLevel(0f, Float.NaN), 0f)
        assertEquals(0f, OrbDynamics.clampLevel(Float.NaN), 0f)
    }
}
