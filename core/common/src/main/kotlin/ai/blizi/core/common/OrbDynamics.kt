package ai.blizi.core.common

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * Pure motion model for the photo-orb interface. Kept free of Android/Compose types so the
 * timing, state differences and audio reactivity can be unit-tested on the host JVM.
 *
 * All angles are degrees, times are seconds. `seconds` is animation time that only advances
 * while the screen is on and the activity is resumed; callers freeze it when backgrounded.
 */
object OrbDynamics {
    /** Decorative animation cadence. 30 fps keeps the interface fluid and the battery cost low. */
    const val FRAME_INTERVAL_MS = 33L

    private const val TWO_PI = 2.0 * PI

    // ---- ring motion -----------------------------------------------------------------------

    /** Rotation of the outer tick dial. Positive is clockwise. */
    fun dialAngleDeg(mode: BliziMode, seconds: Float): Float = when (mode) {
        BliziMode.IDLE -> seconds * 4f
        BliziMode.LISTENING -> seconds * 11f
        BliziMode.THINKING -> seconds * 34f
        BliziMode.SPEAKING -> seconds * 9f
        BliziMode.EXECUTING -> quantize(seconds * 27f, 2f)
        BliziMode.ERROR -> errorDialJitter(seconds)
    }

    /** Rotation of the cyan arc ring. Negative is counter-clockwise. */
    fun arcAngleDeg(mode: BliziMode, seconds: Float): Float = when (mode) {
        BliziMode.IDLE -> -seconds * 6f
        BliziMode.LISTENING -> -seconds * 17f
        BliziMode.THINKING -> -seconds * 48f
        BliziMode.SPEAKING -> -seconds * 13f
        BliziMode.EXECUTING -> -quantize(seconds * 36f, 3f)
        BliziMode.ERROR -> -errorArcJitter(seconds)
    }

    private fun errorDialJitter(t: Float): Float = sin(t * 11f) * 0.7f + sin(t * 17.3f) * 0.3f
    private fun errorArcJitter(t: Float): Float = sin(t * 10f) * 0.5f + sin(t * 15.7f) * 0.25f

    /** Executing uses a stepped, mechanical rotation; other modes move smoothly. */
    private fun quantize(value: Float, stepDeg: Float): Float = floor(value / stepDeg) * stepDeg

    // ---- orb scale / glow ------------------------------------------------------------------

    /** Breathing + (when speaking) real audio-level scale. No rotation or position here. */
    fun clusterScale(mode: BliziMode, seconds: Float, audioLevel: Float = 0f): Float {
        val (period, amplitude, offset) = when (mode) {
            BliziMode.IDLE -> Triple(3.6f, 0.010f, 0f)
            BliziMode.LISTENING -> Triple(1.5f, 0.020f, 0f)
            BliziMode.THINKING -> Triple(0.9f, 0.014f, -0.010f)
            BliziMode.SPEAKING -> Triple(2.8f, 0.008f, 0f)
            BliziMode.EXECUTING -> Triple(2.0f, 0.007f, 0f)
            BliziMode.ERROR -> Triple(2.6f, 0.006f, -0.010f)
        }
        val breath = sin(TWO_PI * seconds / period).toFloat() * amplitude
        val audio = if (mode == BliziMode.SPEAKING) 0.055f * clampLevel(audioLevel) else 0f
        val tremor = if (mode == BliziMode.ERROR) 0.003f * sin(seconds * 19f) else 0f
        return 1f + offset + breath + audio + tremor
    }

    /** Image alpha for the photo layers: thinking dims slightly, error drains more colour. */
    fun orbAlpha(mode: BliziMode): Float = when (mode) {
        BliziMode.THINKING -> 0.90f
        BliziMode.ERROR -> 0.82f
        else -> 1f
    }

    /** 0..1.25 glow intensity. Speaking is driven primarily by the real audio level. */
    fun glowStrength(mode: BliziMode, seconds: Float, audioLevel: Float = 0f): Float {
        val level = clampLevel(audioLevel)
        val raw = when (mode) {
            BliziMode.IDLE -> 0.55f + 0.12f * sin(TWO_PI * seconds / 3.6f).toFloat()
            BliziMode.LISTENING -> 0.68f + 0.20f * sin(TWO_PI * seconds / 1.5f).toFloat()
            BliziMode.THINKING -> 0.60f + 0.18f * sin(TWO_PI * seconds / 0.9f + 0.8f).toFloat()
            BliziMode.SPEAKING -> 0.35f + 0.62f * level + 0.06f * sin(TWO_PI * seconds / 2.8f).toFloat()
            BliziMode.EXECUTING -> 0.58f + 0.10f * sin(TWO_PI * seconds / 2.0f).toFloat()
            BliziMode.ERROR -> 0.42f + 0.22f * sin(TWO_PI * seconds / 2.6f - 0.9f).toFloat()
        }
        return raw.coerceIn(0.05f, 1.25f)
    }

    // ---- particles / scan ---------------------------------------------------------------

    fun particleAlpha(mode: BliziMode): Float = when (mode) {
        BliziMode.IDLE -> 0.45f
        BliziMode.LISTENING -> 0.70f
        BliziMode.THINKING -> 0.50f
        BliziMode.SPEAKING -> 0.65f
        BliziMode.EXECUTING -> 0.55f
        BliziMode.ERROR -> 0.40f
    }

    /** Drift speed in stage heights per second. */
    fun particleSpeed(mode: BliziMode): Float = when (mode) {
        BliziMode.IDLE -> 0.035f
        BliziMode.LISTENING -> 0.065f
        BliziMode.THINKING -> 0.090f
        BliziMode.SPEAKING -> 0.050f
        BliziMode.EXECUTING -> 0.110f
        BliziMode.ERROR -> 0.018f
    }

    fun scanAlpha(mode: BliziMode): Float = when (mode) {
        BliziMode.IDLE -> 0.07f
        BliziMode.LISTENING -> 0.12f
        BliziMode.THINKING -> 0.18f
        BliziMode.SPEAKING -> 0.13f
        BliziMode.EXECUTING -> 0.17f
        BliziMode.ERROR -> 0.07f
    }

    fun scanPeriod(mode: BliziMode): Float = when (mode) {
        BliziMode.IDLE -> 6.5f
        BliziMode.LISTENING -> 2.8f
        BliziMode.THINKING -> 1.5f
        BliziMode.SPEAKING -> 2.2f
        BliziMode.EXECUTING -> 1.2f
        BliziMode.ERROR -> 6.0f
    }

    /** 0..1 position of the vertical scan band. */
    fun scanPosition(mode: BliziMode, seconds: Float): Float = fract(seconds / scanPeriod(mode))

    // ---- state-only overlays ------------------------------------------------------------

    /**
     * Expansion progress (0 = born at orb, 1 = dissolved) for each listening ripple ring,
     * or null outside [BliziMode.LISTENING].
     */
    fun rippleProgress(mode: BliziMode, seconds: Float, index: Int, count: Int = 3): Float? {
        if (mode != BliziMode.LISTENING) return null
        val safeCount = count.coerceAtLeast(1)
        val offset = (index % safeCount) / safeCount.toFloat()
        return fract(seconds / 2.2f + offset)
    }

    /** Rotating radar-sweep angle for thinking, or null in other modes. */
    fun sweepDegrees(mode: BliziMode, seconds: Float): Float? =
        if (mode == BliziMode.THINKING) fract((seconds * 150f + 20f) / 360f) * 360f else null

    /** Start angle of the executing comet arc, or null in other modes. */
    fun progressStartDeg(mode: BliziMode, seconds: Float): Float? =
        if (mode == BliziMode.EXECUTING) -90f + 360f * fract(seconds / 2.2f) else null

    /**
     * One bar of the circular equalizer shown while speaking. Scales linearly with the audio
     * level (so silence collapses the bars) and varies smoothly around the circle over time.
     */
    fun audioBarLevel(index: Int, count: Int, seconds: Float, audioLevel: Float): Float {
        val level = clampLevel(audioLevel)
        if (level <= 0f || count <= 0) return 0f
        val local = (index.toFloat() / count.toFloat()) * TWO_PI.toFloat()
        val modulation = sin(seconds * 2.1f + local * 2f) * 1.35f
        val wave = 0.25f + 0.75f * abs(sin(seconds * 5.6f + modulation + local * 3f))
        return (level * wave).coerceIn(0f, 1f)
    }

    // ---- audio helpers ------------------------------------------------------------------

    /**
     * Deterministic synthetic speech envelope used ONLY by the Phase 2 preview. It has
     * syllable-like bursts, pauses and varying emphasis so the speaking visuals can be
     * exercised before real TTS audio exists (Phase 4 replaces it with the real level).
     */
    fun previewLevel(seconds: Float): Float {
        val phrase = sin(seconds * 0.95f)
        val gate = smoothstep(-0.15f, 0.25f, phrase)
        val syllable = abs(sin(seconds * 5.8f)) *
            (0.55f + 0.45f * abs(sin(seconds * 2.3f + 0.7f)))
        val emphasis = 0.8f + 0.2f * sin(seconds * 11f)
        return (gate * syllable * emphasis).coerceIn(0f, 1f)
    }

    /** One-pole attack/release smoothing step for a 0..1 audio level. */
    fun smoothLevel(
        current: Float,
        target: Float,
        attack: Float = 0.55f,
        release: Float = 0.18f,
    ): Float {
        val c = clampLevel(current)
        val t = clampLevel(target)
        return (c + (t - c) * (if (t > c) attack else release)).coerceIn(0f, 1f)
    }

    fun clampLevel(level: Float): Float = if (level.isNaN()) 0f else level.coerceIn(0f, 1f)

    private fun fract(value: Float): Float = value - floor(value)

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
