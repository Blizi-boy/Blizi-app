package ai.blizi.feature.orb

import ai.blizi.core.common.BliziMode
import ai.blizi.feature.voice.VoiceFeatures
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.isActive

/**
 * "Sleek web" Blizi face: dark glass disc, breathing accent aura, tall glowing capsule eyes
 * with randomized natural blinks, spring-damped gaze, a tap-triggered 420 ms `> <` squint and
 * a voice-driven morphing mouth (real PCM features or simulated preview shapes).
 *
 * All motion is driven by one [withFrameNanos] loop that pauses while the lifecycle is stopped.
 * [voiceFeatures] is read every frame (and once during composition so snapshot callers
 * recompose), and mouth features are smoothed with an exponential attack 0.56 / release 0.24.
 */
@Composable
fun BliziOrbFace(
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures,
    mood: BliziMode = BliziMode.IDLE,
    size: Dp = 64.dp,
    modifier: Modifier = Modifier,
    lookAt: Offset = Offset.Zero,
    isTyping: Boolean = false,
    isPreview: Boolean = false,
    accentOverride: Color? = null,
    onClick: () -> Unit = {},
) {
    val state = remember { OrbFaceState() }
    val accent = accentOverride ?: moodAccent(mood)

    // Read once during composition so a lambda backed by Compose state subscribes this
    // composable to updates; the frame loop also reads the latest lambda every frame.
    voiceFeatures()

    val latestVoiceFeatures = rememberUpdatedState(voiceFeatures)
    val latestMood = rememberUpdatedState(mood)
    val latestLookAt = rememberUpdatedState(lookAt)
    val latestTyping = rememberUpdatedState(isTyping)
    val latestPreview = rememberUpdatedState(isPreview)
    val latestOnClick = rememberUpdatedState(onClick)

    val smilePath = remember { Path() }
    val frownPath = remember { Path() }
    val wavyPath = remember { Path() }
    val chevronLeft = remember { Path() }
    val chevronRight = remember { Path() }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, state) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var lastNanos = 0L
            while (isActive) {
                withFrameNanos { frameNanos ->
                    val dt = if (lastNanos == 0L) 0f else (frameNanos - lastNanos) / 1_000_000_000f
                    lastNanos = frameNanos
                    state.step(
                        dtRaw = dt,
                        features = latestVoiceFeatures.value(),
                        mood = latestMood.value,
                        isTyping = latestTyping.value,
                        isPreview = latestPreview.value,
                        lookAt = latestLookAt.value,
                    )
                }
            }
        }
    }

    Canvas(
        modifier = modifier
            .size(size)
            .pointerInput(state) {
                detectTapGestures(
                    onTap = {
                        state.triggerSquint()
                        latestOnClick.value()
                    },
                )
            },
    ) {
        val canvasSize = this.size
        val u = canvasSize.minDimension / 100f
        if (u <= 0f) return@Canvas
        drawOrbFace(
            u = u,
            center = Offset(canvasSize.width / 2f, canvasSize.height / 2f),
            accent = accent,
            mood = mood,
            isTyping = isTyping,
            isPreview = isPreview,
            seconds = state.seconds,
            breath = state.breath,
            boost = state.audioBoost.coerceIn(0f, 1f),
            blinkOpen = state.blinkOpen.coerceIn(0f, 1f),
            squint = state.squint.coerceIn(0f, 1f),
            gazeX = state.gazeX,
            gazeY = state.gazeY,
            fOverall = state.fOverall,
            fLow = state.fLow,
            fMid = state.fMid,
            fHigh = state.fHigh,
            smilePath = smilePath,
            frownPath = frownPath,
            wavyPath = wavyPath,
            chevronLeft = chevronLeft,
            chevronRight = chevronRight,
        )
    }
}

private fun moodAccent(mood: BliziMode): Color = when (mood) {
    BliziMode.IDLE -> Color(0xFF4A90E2)
    BliziMode.LISTENING -> Color(0xFF00D4FF)
    BliziMode.THINKING -> Color(0xFFFFC24D)
    BliziMode.SPEAKING -> Color(0xFF00FF88)
    BliziMode.EXECUTING -> Color(0xFFFF9900)
    BliziMode.ERROR -> Color(0xFFFF4444)
}

// ---------------------------------------------------------------------------------------------
// Simulation state (main thread only). Outputs are snapshot float states read by the Canvas.
// ---------------------------------------------------------------------------------------------

private const val BLINK_DURATION = 0.165f
private const val SQUINT_DURATION = 0.42f
private const val SPRING_MAX_STEP = 1f / 120f
private const val MOUTH_ATTACK = 0.56f
private const val MOUTH_RELEASE = 0.24f
// Preview speaking cycle boundaries (seconds): AH | OO | EE | pause.
private const val PREVIEW_CYCLE = 2.39f
private const val PREVIEW_AH_END = 0.65f
private const val PREVIEW_OO_END = 1.23f
private const val PREVIEW_EE_END = 1.77f

private class OrbFaceState {
    // Snapshot outputs consumed by the Canvas draw block.
    var seconds by mutableFloatStateOf(0f)
    var breath by mutableFloatStateOf(0f)
    var audioBoost by mutableFloatStateOf(0f)
    var blinkOpen by mutableFloatStateOf(1f)
    var squint by mutableFloatStateOf(0f)
    var gazeX by mutableFloatStateOf(0f)
    var gazeY by mutableFloatStateOf(0f)
    var fOverall by mutableFloatStateOf(0f)
    var fLow by mutableFloatStateOf(0f)
    var fMid by mutableFloatStateOf(0f)
    var fHigh by mutableFloatStateOf(0f)

    // Simulation-only fields.
    private val rng = Random.Default
    private var gazeVelX = 0f
    private var gazeVelY = 0f
    private var saccadeX = 0f
    private var saccadeY = 0f
    private var saccadeTimer = 1.2f

    private var blinkTime = -1f
    private var blinkTimer = 2.3f + rng.nextFloat() * 3.4f
    private var secondBlinkQueued = false
    private var blinkIsSecond = false

    private var squintActive = false
    private var squintStart = 0f

    private var previewClock = 0f

    fun triggerSquint() {
        squintActive = true
        squintStart = seconds
    }

    fun step(
        dtRaw: Float,
        features: VoiceFeatures,
        mood: BliziMode,
        isTyping: Boolean,
        isPreview: Boolean,
        lookAt: Offset,
    ) {
        val dt = dtRaw.coerceIn(0f, 0.1f)
        seconds += dt
        val t = seconds
        breath = 0.5f + 0.5f * sin(t * 1.55f)

        val rawOverall = features.overall.coerceIn(0f, 1f)
        val rawLow = features.low.coerceIn(0f, 1f)
        val rawMid = features.mid.coerceIn(0f, 1f)
        val rawHigh = features.high.coerceIn(0f, 1f)

        // Aura and eye swell follow the measured overall level.
        audioBoost = blend(audioBoost, rawOverall, dt)

        // Mouth feature targets.
        var tOverall = 0f
        var tLow = 0f
        var tMid = 0f
        var tHigh = 0f
        if (mood == BliziMode.SPEAKING) {
            if (isPreview) {
                previewClock += dt
                val p = previewClock % PREVIEW_CYCLE
                when {
                    p < PREVIEW_AH_END -> {
                        tOverall = 0.72f; tLow = 0.42f; tMid = 0.78f; tHigh = 0.22f
                    }
                    p < PREVIEW_OO_END -> {
                        tOverall = 0.64f; tLow = 0.95f; tMid = 0.48f; tHigh = 0.05f
                    }
                    p < PREVIEW_EE_END -> {
                        tOverall = 0.70f; tLow = 0.06f; tMid = 0.34f; tHigh = 0.95f
                    }
                    else -> Unit // pause -> flat bar
                }
            } else {
                tOverall = rawOverall
                tLow = rawLow
                tMid = rawMid
                tHigh = rawHigh
            }
        } else {
            previewClock = 0f
        }
        fOverall = blend(fOverall, tOverall, dt)
        fLow = blend(fLow, tLow, dt)
        fMid = blend(fMid, tMid, dt)
        fHigh = blend(fHigh, tHigh, dt)

        // Gaze target per mood.
        val lx = lookAt.x.coerceIn(-1f, 1f)
        val ly = lookAt.y.coerceIn(-1f, 1f)
        var tx = 0f
        var ty = 0f
        when (mood) {
            BliziMode.IDLE -> {
                saccadeTimer -= dt
                if (saccadeTimer <= 0f) {
                    saccadeTimer = 2.2f + rng.nextFloat() * 2.8f
                    saccadeX = (rng.nextFloat() * 2f - 1f) * 0.11f
                    saccadeY = (rng.nextFloat() * 2f - 1f) * 0.08f
                }
                tx = (lx + saccadeX).coerceIn(-1f, 1f)
                ty = (ly + saccadeY).coerceIn(-1f, 1f)
            }
            BliziMode.LISTENING -> {
                tx = 0.10f * sin(t * 0.9f)
                ty = -0.36f + 0.05f * sin(t * 1.3f)
            }
            BliziMode.THINKING -> {
                tx = 0.55f * sin(t * 1.8f)
                ty = -0.40f + 0.10f * sin(t * 0.95f + 0.6f)
            }
            BliziMode.SPEAKING -> {
                tx = (lx * 0.40f + 0.10f * sin(t * 1.1f)).coerceIn(-1f, 1f)
                ty = (ly * 0.40f - 0.06f + 0.05f * sin(t * 0.8f)).coerceIn(-1f, 1f)
            }
            BliziMode.EXECUTING -> {
                tx = 0.72f * sin(t * 2.5f)
                ty = 0.16f + 0.12f * sin(t * 1.25f)
            }
            BliziMode.ERROR -> {
                tx = 0.28f * sin(t * 12f)
                ty = 0.08f * sin(t * 9.3f + 0.5f)
            }
        }

        // Spring-damped gaze: stiffness 175 while typing / EXECUTING, else 95.
        val stiffness = if (isTyping || mood == BliziMode.EXECUTING) 175f else 95f
        val damping = if (isTyping) 19f else 16f
        var gx = gazeX
        var gy = gazeY
        var vx = gazeVelX
        var vy = gazeVelY
        var remaining = dt
        var guard = 0
        while (remaining > 0.00001f && guard < 16) {
            val h = if (remaining > SPRING_MAX_STEP) SPRING_MAX_STEP else remaining
            vx += (stiffness * (tx - gx) - damping * vx) * h
            vy += (stiffness * (ty - gy) - damping * vy) * h
            gx = (gx + vx * h).coerceIn(-1.1f, 1.1f)
            gy = (gy + vy * h).coerceIn(-1.1f, 1.1f)
            remaining -= h
            guard++
        }
        gazeVelX = vx
        gazeVelY = vy
        gazeX = gx
        gazeY = gy

        // Blink: 2.3-5.7 s intervals, 24% double blink, ~165 ms total.
        if (blinkTime >= 0f) {
            blinkTime += dt
            if (blinkTime >= BLINK_DURATION) {
                blinkTime = -1f
                when {
                    blinkIsSecond -> {
                        blinkIsSecond = false
                        blinkTimer = 2.3f + rng.nextFloat() * 3.4f
                    }
                    secondBlinkQueued -> {
                        secondBlinkQueued = false
                        blinkIsSecond = true
                        blinkTimer = 0.085f + rng.nextFloat() * 0.045f
                    }
                    else -> blinkTimer = 2.3f + rng.nextFloat() * 3.4f
                }
            }
        } else {
            blinkTimer -= dt
            if (blinkTimer <= 0f) {
                blinkTime = 0f
                if (!blinkIsSecond) {
                    secondBlinkQueued = rng.nextFloat() < 0.24f
                }
            }
        }
        val closed = when {
            blinkTime < 0f -> 0f
            blinkTime < 0.068f -> smooth01(blinkTime / 0.068f)
            blinkTime < 0.084f -> 1f
            else -> 1f - smooth01(((blinkTime - 0.084f) / 0.081f).coerceIn(0f, 1f))
        }
        blinkOpen = 1f - closed

        // Tap squint: 420 ms envelope.
        if (squintActive) {
            val p = (t - squintStart) / SQUINT_DURATION
            if (p >= 1f) {
                squintActive = false
                squint = 0f
            } else {
                squint = when {
                    p < 0.16f -> smooth01((p / 0.16f).coerceIn(0f, 1f))
                    p > 0.62f -> smooth01(((1f - p) / 0.38f).coerceIn(0f, 1f))
                    else -> 1f
                }
            }
        } else {
            squint = 0f
        }
    }
}

/** Exponential smoothing with a per-frame attack 0.56 / release 0.24, scaled by frame time. */
private fun blend(current: Float, target: Float, dt: Float): Float {
    if (dt <= 0f) return current
    val perFrame = if (target > current) MOUTH_ATTACK else MOUTH_RELEASE
    val frames = (dt * 60f).coerceAtMost(6f)
    val factor = 1f - (1f - perFrame).pow(frames)
    return current + (target - current) * factor
}

private fun smooth01(x: Float): Float {
    val c = x.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
}

// ---------------------------------------------------------------------------------------------
// Canvas drawing (normalized 100 x 100 coordinate space, 1 unit = u pixels)
// ---------------------------------------------------------------------------------------------

private fun DrawScope.drawOrbFace(
    u: Float,
    center: Offset,
    accent: Color,
    mood: BliziMode,
    isTyping: Boolean,
    isPreview: Boolean,
    seconds: Float,
    breath: Float,
    boost: Float,
    blinkOpen: Float,
    squint: Float,
    gazeX: Float,
    gazeY: Float,
    fOverall: Float,
    fLow: Float,
    fMid: Float,
    fHigh: Float,
    smilePath: Path,
    frownPath: Path,
    wavyPath: Path,
    chevronLeft: Path,
    chevronRight: Path,
) {
    val cx = center.x
    val cy = center.y

    // 1. Dark glass vignette disc: r = 46u.
    val discR = 46f * u
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFF020A10).copy(alpha = 0.92f),
                Color(0xFF031018).copy(alpha = 0.72f),
                Color.Transparent,
            ),
            center = center,
            radius = discR,
        ),
        radius = discR,
        center = center,
    )

    // 2. Breathing inner aura: r = (33 + breath * 2.5 + audioBoost * 5) * u.
    val auraR = (33f + breath * 2.5f + boost * 5f) * u
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                accent.copy(alpha = 0.32f),
                accent.copy(alpha = 0.10f),
                Color.Transparent,
            ),
            center = center,
            radius = auraR,
        ),
        radius = auraR,
        center = center,
    )

    // 3. Subtle aperture ring: r = 41.5u, stroke 0.9u.
    val ringR = 41.5f * u
    val ringStroke = Stroke(width = 0.9f * u)
    if (mood == BliziMode.THINKING) {
        // Dashed 8u / 6u around the circumference.
        val circumference = 2f * PI.toFloat() * ringR
        val dashLen = 8f * u
        val period = dashLen + 6f * u
        val count = floor(circumference / period).toInt().coerceAtLeast(1)
        val stepDeg = 360f / count
        val sweepDeg = (dashLen / period) * stepDeg
        val ringTopLeft = Offset(cx - ringR, cy - ringR)
        val ringSize = Size(ringR * 2f, ringR * 2f)
        val dashColor = accent.copy(alpha = 0.45f)
        for (i in 0 until count) {
            drawArc(
                color = dashColor,
                startAngle = i * stepDeg - 90f,
                sweepAngle = sweepDeg,
                useCenter = false,
                topLeft = ringTopLeft,
                size = ringSize,
                style = ringStroke,
            )
        }
    } else {
        val ringAlpha = if (mood == BliziMode.EXECUTING) 0.45f else 0.18f
        drawCircle(
            color = accent.copy(alpha = ringAlpha),
            radius = ringR,
            center = center,
            style = ringStroke,
        )
    }

    // 4. Tall glowing capsule eyes.
    val eyeSpread = 17.5f
    val eyeBaseY = 41f
    val eyeWidthUnits = if (mood == BliziMode.THINKING) 11.5f else 12.2f
    val eyeHeightUnits = when (mood) {
        BliziMode.IDLE -> if (isTyping) 20.5f else 22.5f
        BliziMode.LISTENING -> 24f
        BliziMode.THINKING -> 14f
        BliziMode.EXECUTING -> 16f
        BliziMode.SPEAKING -> 18f + boost * 11f
        BliziMode.ERROR -> 22.5f
    }
    var leftTilt = 0f
    var rightTilt = 0f
    if (mood == BliziMode.THINKING) {
        leftTilt = -2.2f
        rightTilt = 1.2f
    } else if (mood == BliziMode.ERROR) {
        leftTilt = 1.5f
        rightTilt = -1.5f
    }

    val eyeShiftX = gazeX * 1.8f
    val eyeShiftY = gazeY * 1.5f
    val foreshorten = 1f - 0.10f * abs(gazeX).coerceAtMost(1f)
    val eyeW = eyeWidthUnits * foreshorten * u
    val openH = eyeHeightUnits * u * blinkOpen
    // Keep a hairline capsule when fully closed so a blink still reads as a lid.
    val drawH = openH.coerceAtLeast(0.9f * u)
    val squintEase = smooth01(squint)
    val eyeAlpha = 1f - squintEase
    val chevronAlpha = squintEase

    val leftEye = Offset(
        cx + (-eyeSpread + eyeShiftX) * u,
        cy + (eyeBaseY - 50f + eyeShiftY + leftTilt) * u,
    )
    val rightEye = Offset(
        cx + (eyeSpread + eyeShiftX) * u,
        cy + (eyeBaseY - 50f + eyeShiftY + rightTilt) * u,
    )

    val accentLight = lerp(accent, Color.White, 0.38f)
    val accentDeep = lerp(accent, Color.Black, 0.18f)

    if (eyeAlpha > 0.01f) {
        val glowWeight = 0.55f + 0.45f * blinkOpen

        fun drawEye(ec: Offset) {
            // Soft outer bloom: larger translucent capsules behind the eye.
            val outerW = eyeW + 8.5f * u
            val outerH = (drawH + 10f * u) * (0.28f + 0.72f * blinkOpen)
            drawCapsule(ec, outerW, outerH, accent.copy(alpha = 0.10f * eyeAlpha * glowWeight))
            val midW = eyeW + 3.6f * u
            val midH = (drawH + 4.2f * u) * (0.35f + 0.65f * blinkOpen)
            drawCapsule(ec, midW, midH, accent.copy(alpha = 0.20f * eyeAlpha * glowWeight))

            // Glowing capsule body (rounded ends: corner radius = width / 2).
            drawCapsuleGradient(ec, eyeW, drawH, accentLight, accent, accentDeep, eyeAlpha)

            // White upper-left specular glint, r = 2.1u * scale.
            if (blinkOpen > 0.35f) {
                val glintScale = (0.60f + 0.40f * blinkOpen) * foreshorten
                val glintR = 2.1f * u * glintScale
                val glintY = ec.y - min(drawH * 0.24f, 4.8f * u)
                drawCircle(
                    color = Color.White.copy(alpha = 0.88f * eyeAlpha),
                    radius = glintR,
                    center = Offset(ec.x - eyeW * 0.17f, glintY),
                )
            }
        }

        drawEye(leftEye)
        drawEye(rightEye)
    }

    if (chevronAlpha > 0.01f) {
        // Tap squint: left eye becomes ">", right eye becomes "<".
        val cs = 0.82f + 0.18f * chevronAlpha
        val halfW = 4.2f * u * cs
        val halfH = 5.8f * u * cs

        chevronLeft.reset()
        chevronLeft.moveTo(leftEye.x - halfW, leftEye.y - halfH)
        chevronLeft.lineTo(leftEye.x + halfW, leftEye.y)
        chevronLeft.lineTo(leftEye.x - halfW, leftEye.y + halfH)

        chevronRight.reset()
        chevronRight.moveTo(rightEye.x + halfW, rightEye.y - halfH)
        chevronRight.lineTo(rightEye.x - halfW, rightEye.y)
        chevronRight.lineTo(rightEye.x + halfW, rightEye.y + halfH)

        val glowStyle = Stroke(width = 7.5f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val mainStyle = Stroke(width = 3.0f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val glowColor = accent.copy(alpha = 0.20f * chevronAlpha)
        drawPath(chevronLeft, glowColor, style = glowStyle)
        drawPath(chevronRight, glowColor, style = glowStyle)
        val mainColor = accent.copy(alpha = 0.95f * chevronAlpha)
        drawPath(chevronLeft, mainColor, style = mainStyle)
        drawPath(chevronRight, mainColor, style = mainStyle)
    }

    // 5. Mouth at (50u + gazeX * 0.62u, 72u + gazeY * 0.42u).
    val mouthX = cx + gazeX * 0.62f * u
    val mouthY = cy + (22f + gazeY * 0.42f) * u
    drawOrbMouth(
        u = u,
        mouthX = mouthX,
        mouthY = mouthY,
        accent = accent,
        mood = mood,
        isTyping = isTyping,
        isPreview = isPreview,
        seconds = seconds,
        squint = squintEase,
        fOverall = fOverall,
        fLow = fLow,
        fMid = fMid,
        fHigh = fHigh,
        smilePath = smilePath,
        frownPath = frownPath,
        wavyPath = wavyPath,
    )
}

private fun DrawScope.drawOrbMouth(
    u: Float,
    mouthX: Float,
    mouthY: Float,
    accent: Color,
    mood: BliziMode,
    isTyping: Boolean,
    isPreview: Boolean,
    seconds: Float,
    squint: Float,
    fOverall: Float,
    fLow: Float,
    fMid: Float,
    fHigh: Float,
    smilePath: Path,
    frownPath: Path,
    wavyPath: Path,
) {
    val stroke = Stroke(width = 2.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)

    // Tap squint: wavy curve replaces the mouth for the 420 ms squint.
    if (squint > 0.02f) {
        val halfWave = 4.75f * u
        val amp = 2.2f * u
        var x = mouthX - halfWave * 2f
        wavyPath.reset()
        wavyPath.moveTo(x, mouthY)
        for (i in 0 until 4) {
            val dir = if (i % 2 == 0) -1f else 1f
            wavyPath.cubicTo(
                x + halfWave * 0.33f, mouthY + dir * amp,
                x + halfWave * 0.67f, mouthY + dir * amp,
                x + halfWave, mouthY,
            )
            x += halfWave
        }
        drawPath(wavyPath, accent.copy(alpha = 0.65f * squint), style = stroke)
        return
    }

    when (mood) {
        BliziMode.ERROR -> {
            // Downward curve (frown).
            val w = 7.0f * u
            frownPath.reset()
            frownPath.moveTo(mouthX - w, mouthY + 1.6f * u)
            frownPath.cubicTo(
                mouthX - w * 0.45f, mouthY - 3.2f * u,
                mouthX + w * 0.45f, mouthY - 3.2f * u,
                mouthX + w, mouthY + 1.6f * u,
            )
            drawPath(frownPath, accent.copy(alpha = 0.62f), style = stroke)
        }

        BliziMode.LISTENING, BliziMode.THINKING, BliziMode.EXECUTING -> {
            drawMouthBars(u, mouthX, mouthY, accent, mood, seconds)
        }

        BliziMode.SPEAKING -> {
            if (fOverall <= 0.025f) {
                // Silence (or preview pause): completely still flat rounded bar 14u x 2.6u.
                val barW = 14f * u
                val barH = 2.6f * u
                drawRoundRect(
                    color = accent.copy(alpha = 0.55f),
                    topLeft = Offset(mouthX - barW * 0.5f, mouthY - barH * 0.5f),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barH * 0.5f, barH * 0.5f),
                )
            } else {
                val jawOpen = (fMid * 0.8f + fOverall * 0.45f).coerceIn(0f, 1f)
                val roundness = (fLow * 0.9f).coerceIn(0f, 1f)
                val widen = (fHigh * 0.9f).coerceIn(0f, 1f)
                val mouthW = (19f - roundness * 8.5f + widen * 14.5f).coerceIn(10f, 34f) * u
                val mouthH = (3.2f + jawOpen * 13.5f + roundness * 3.2f - widen * 3.6f)
                    .coerceIn(3.2f, 18.5f) * u
                val topLeft = Offset(mouthX - mouthW * 0.5f, mouthY - mouthH * 0.5f)
                val mouthSize = Size(mouthW, mouthH)
                val cr = min(mouthW, mouthH) * 0.5f
                val corner = CornerRadius(cr, cr)

                // Filled translucent body.
                drawRoundRect(
                    color = accent.copy(alpha = 0.35f),
                    topLeft = topLeft,
                    size = mouthSize,
                    cornerRadius = corner,
                )
                // Inner glow ellipse when the mouth is open enough.
                if (mouthH > 6.5f * u) {
                    val glowW = mouthW * 0.62f
                    val glowH = mouthH * 0.36f
                    val glowCy = mouthY - mouthH * 0.10f
                    drawOval(
                        color = Color.White.copy(alpha = 0.20f),
                        topLeft = Offset(mouthX - glowW * 0.5f, glowCy - glowH * 0.5f),
                        size = Size(glowW, glowH),
                    )
                    drawOval(
                        color = accent.copy(alpha = 0.32f),
                        topLeft = Offset(mouthX - glowW * 0.36f, glowCy - glowH * 0.36f),
                        size = Size(glowW * 0.72f, glowH * 0.72f),
                    )
                }
                // 2.4u accent stroke.
                drawRoundRect(
                    color = accent.copy(alpha = 0.92f),
                    topLeft = topLeft,
                    size = mouthSize,
                    cornerRadius = corner,
                    style = Stroke(width = 2.4f * u),
                )
            }
        }

        BliziMode.IDLE -> {
            if (isTyping || isPreview) {
                // Active/focus idle: subtle pulsing pills instead of the resting smile.
                drawMouthBars(u, mouthX, mouthY, accent, mood, seconds)
            } else {
                // Completely still curved smile (no idle wiggling).
                val w = 7.2f * u
                smilePath.reset()
                smilePath.moveTo(mouthX - w, mouthY - 0.9f * u)
                smilePath.cubicTo(
                    mouthX - w * 0.45f, mouthY + 3.6f * u,
                    mouthX + w * 0.45f, mouthY + 3.6f * u,
                    mouthX + w, mouthY - 0.9f * u,
                )
                drawPath(smilePath, accent.copy(alpha = 0.45f), style = stroke)
            }
        }
    }
}

/** Five minimal pulsing pill bars for LISTENING / THINKING / EXECUTING (and focus idle). */
private fun DrawScope.drawMouthBars(
    u: Float,
    mouthX: Float,
    mouthY: Float,
    accent: Color,
    mood: BliziMode,
    seconds: Float,
) {
    val ampUnits = when (mood) {
        BliziMode.LISTENING -> 3.0f
        BliziMode.THINKING -> 2.4f
        BliziMode.EXECUTING -> 2.8f
        else -> 2.2f
    }
    val speed = when (mood) {
        BliziMode.LISTENING -> 5.2f
        BliziMode.THINKING -> 3.6f
        BliziMode.EXECUTING -> 6.4f
        else -> 4.0f
    }
    val barW = 2.1f * u
    val spacing = 3.7f * u
    val baseH = 2.4f * u
    val amp = ampUnits * u
    for (i in 0 until 5) {
        val wave = 0.5f + 0.5f * sin(seconds * speed + i * 0.9f)
        val h = baseH + amp * wave
        val x = mouthX + (i - 2) * spacing
        drawRoundRect(
            color = accent.copy(alpha = 0.40f + 0.30f * wave),
            topLeft = Offset(x - barW * 0.5f, mouthY - h * 0.5f),
            size = Size(barW, h),
            cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f),
        )
    }
}

/** Filled capsule helper. Tall capsules get corner radius = width / 2. */
private fun DrawScope.drawCapsule(
    center: Offset,
    width: Float,
    height: Float,
    color: Color,
) {
    if (width <= 0f || height <= 0f) return
    val r = min(width, height) * 0.5f
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - width * 0.5f, center.y - height * 0.5f),
        size = Size(width, height),
        cornerRadius = CornerRadius(r, r),
    )
}

/** Capsule filled with a vertical glowing gradient (light top, accent middle, deep bottom). */
private fun DrawScope.drawCapsuleGradient(
    center: Offset,
    width: Float,
    height: Float,
    top: Color,
    mid: Color,
    bottom: Color,
    alpha: Float,
) {
    if (width <= 0f || height <= 0f) return
    val r = min(width, height) * 0.5f
    val topY = center.y - height * 0.5f
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                top.copy(alpha = alpha),
                mid.copy(alpha = alpha),
                bottom.copy(alpha = alpha),
            ),
            startY = topY,
            endY = topY + height,
        ),
        topLeft = Offset(center.x - width * 0.5f, topY),
        size = Size(width, height),
        cornerRadius = CornerRadius(r, r),
    )
}
