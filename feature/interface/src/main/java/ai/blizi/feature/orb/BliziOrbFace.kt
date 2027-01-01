package ai.blizi.feature.orb

import ai.blizi.core.common.BliziMode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.sin

/**
 * Blizi's animated face: an animated orb with blinking eyes, gaze tracking,
 * and voice-driven mouth morphing.
 *
 * @param voiceFeatures Real-time voice level features from PCM audio.
 * @param mood Current Blizi mood for color theming.
 * @param size Size of the face canvas.
 * @param onClick Called when the user taps the face (triggers a blink/squint).
 */
@Composable
fun BliziOrbFace(
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures,
    mood: BliziMode = BliziMode.IDLE,
    size: Dp = 64.dp,
    onClick: () -> Unit = {},
) {
    // Motion state
    val gazeMotion = remember { OrbMotion() }
    val blinkState = remember { BlinkState() }

    // Eye gaze target (from gaze tracking + typing gaze)
    var gazeTarget by remember { mutableStateOf(Offset.Zero) }

    // Mouth state driven by voice features
    val mouthState = remember { MouthState() }

    // Color scheme based on mood
    val colors = when (mood) {
        BliziMode.IDLE -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFF4A90E2),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFF4A90E2),
            glow = Color(0xFF4A90E2),
        )
        BliziMode.LISTENING -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFF00D4FF),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFF00D4FF),
            glow = Color(0xFF00D4FF),
        )
        BliziMode.THINKING -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFFFFC24D),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFFFFC24D),
            glow = Color(0xFFFFC24D),
        )
        BliziMode.SPEAKING -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFF00FF88),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFF00FF88),
            glow = Color(0xFF00FF88),
        )
        BliziMode.EXECUTING -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFFFF9900),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFFFF9900),
            glow = Color(0xFFFF9900),
        )
        BliziMode.ERROR -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFFFF4444),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFFFF4444),
            glow = Color(0xFFFF4444),
        )
        else -> BliziFaceColors(
            body = Color(0xFF1A2332),
            ring = Color(0xFF4A90E2),
            eye = Color(0xFFFFFFFF),
            mouth = Color(0xFF4A90E2),
            glow = Color(0xFF4A90E2),
        )
    }

    LaunchedEffect(blinkState) {
        while (true) {
            delay((4000 + (Math.random() * 6000).toInt()).toLong())
            // Blink cycle: close (0.1s), closed (0.1s), open (0.1s)
            blinkState.startBlink()
        }
    }

    LaunchedEffect(blinkState, gazeMotion) {
        while (true) {
            val dt = 16f / 1000f // 60fps
            blinkState.update(dt)
            gazeMotion.update(dt)
            delay(16)
        }
    }

    // Read voice features
    val features by rememberUpdatedState(voiceFeatures())

    // Mouth animation driven by voice features
    LaunchedEffect(features) {
        mouthState.update(features)
    }

    Canvas(
        modifier = Modifier
            .size(size)
            .clickable(onClick = onClick)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { _ ->
                        blinkState.startSquint()
                    }
                )
            },
    ) {
        // `this.size` is the DrawScope's canvas size in pixels (the `size: Dp`
        // parameter of BliziOrbFace would otherwise shadow it here).
        val s = this.size.width
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val radius = s / 2f

        // Background: dark glass vignette
        drawCircle(
            color = Color(0xFF0A0F1A),
            center = c,
            radius = radius,
        )

        // Inner aura - breathing glow
        val auraPulse = 0.5f + 0.5f * sin(System.currentTimeMillis() / 1000f * 2f)
        val auraRadius = radius * (0.85f + 0.05f * auraPulse)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    colors.glow.copy(alpha = 0.15f + 0.1f * auraPulse),
                    Color.Transparent,
                ),
                center = c,
                radius = auraRadius,
            ),
            radius = auraRadius,
        )

        // Orb ring (subtle accent ring)
        drawCircle(
            color = colors.ring.copy(alpha = 0.15f),
            center = c,
            radius = radius * 0.92f,
            style = Stroke(width = 2f),
        )

        // Draw mouth
        val mouthColor = colors.mouth
        val mouthScale = mouthState.currentScale
        val mouthWidth = s * 0.28f * mouthScale.x
        val mouthHeight = s * 0.09f * mouthScale.y

        // Mouth outline
        drawRoundRect(
            color = Color(0xFF000000).copy(alpha = 0.4f),
            topLeft = Offset(c.x - mouthWidth / 2, c.y + s * 0.10f - mouthHeight / 2),
            size = Size(mouthWidth, mouthHeight),
            cornerRadius = CornerRadius(mouthWidth / 2, mouthHeight / 2),
        )

        // Mouth fill (luminous inner glow)
        drawRoundRect(
            color = mouthColor.copy(alpha = 0.7f),
            topLeft = Offset(c.x - mouthWidth / 3, c.y + s * 0.10f - mouthHeight / 4),
            size = Size(mouthWidth / 1.5f, mouthHeight / 2),
            cornerRadius = CornerRadius(mouthWidth / 4, mouthHeight / 4),
        )

        // Eyes
        val eyeRadius = s * 0.07f
        val eyeSeparation = s * 0.18f
        val gazeOffset = Offset(gazeTarget.x * s * 0.08f, gazeTarget.y * s * 0.08f)
        val eyeOpen = (1f - blinkState.blinkAmount).coerceIn(0f, 1f)

        // Left eye
        val leftEyeCenter = Offset(c.x - eyeSeparation / 2 + gazeOffset.x, c.y - s * 0.10f + gazeOffset.y)
        drawCircle(
            color = Color(0xFF111111),
            center = leftEyeCenter,
            radius = eyeRadius * eyeOpen,
        )
        // Eye glow
        val eyeGlowColor = colors.eye.copy(alpha = 0.6f)
        drawCircle(
            color = eyeGlowColor,
            center = leftEyeCenter,
            radius = eyeRadius * 0.7f * eyeOpen,
        )
        // Specular highlight
        val highlight = Offset(leftEyeCenter.x - eyeRadius * 0.3f, leftEyeCenter.y - eyeRadius * 0.3f)
        drawCircle(
            color = Color(0xFFFFFFFF),
            center = highlight,
            radius = eyeRadius * 0.25f * eyeOpen,
        )

        // Right eye
        val rightEyeCenter = Offset(c.x + eyeSeparation / 2 + gazeOffset.x, c.y - s * 0.10f + gazeOffset.y)
        drawCircle(
            color = Color(0xFF111111),
            center = rightEyeCenter,
            radius = eyeRadius * eyeOpen,
        )
        drawCircle(
            color = eyeGlowColor,
            center = rightEyeCenter,
            radius = eyeRadius * 0.7f * eyeOpen,
        )
        drawCircle(
            color = Color(0xFFFFFFFF),
            center = Offset(rightEyeCenter.x - eyeRadius * 0.3f, rightEyeCenter.y - eyeRadius * 0.3f),
            radius = eyeRadius * 0.25f * eyeOpen,
        )
    }
}

/**
 * Blink animation state machine.
 */
private class BlinkState {
    private var blinkPhase by mutableStateOf(1f) // 1.0 = fully open, 0.0 = fully closed
    private var blinkTarget: Float = 1f
    private var nextBlinkTime: Long = System.currentTimeMillis() + (3000 + (Math.random() * 6000).toInt())

    val blinkValue: Float
        get() = 1f - blinkPhase

    /** 0 = eyes open, 1 = eyes fully closed. Used by the face renderer. */
    val blinkAmount: Float
        get() = blinkValue

    fun startBlink() {
        blinkPhase = 0f
        blinkTarget = 1f
    }

    fun startSquint() {
        blinkPhase = 0.3f
        blinkTarget = 1f
    }

    fun update(dt: Float) {
        val speed = 8f // blink speed
        if (blinkPhase < blinkTarget) {
            blinkPhase = min(blinkPhase + dt * speed, blinkTarget)
        } else if (System.currentTimeMillis() > nextBlinkTime) {
            startBlink()
            nextBlinkTime = System.currentTimeMillis() + (3000 + (Math.random() * 6000).toInt())
        }
    }
}

/**
 * Orb motion state for gaze tracking.
 */
private class OrbMotion {
    var currentX by mutableStateOf(0f)
    var currentY by mutableStateOf(0f)
    var targetX by mutableStateOf(0f)
    var targetY by mutableStateOf(0f)

    fun update(dt: Float) {
        val speed = 4f
        currentX += (targetX - currentX) * dt * speed
        currentY += (targetY - currentY) * dt * speed
    }

    fun lookAt(x: Float, y: Float) {
        targetX = x.coerceIn(-1f, 1f)
        targetY = y.coerceIn(-1f, 1f)
    }
}

/** Mouth width/height scale factors, consumed by the face renderer. */
private data class MouthScale(val x: Float, val y: Float)

/**
 * Mouth animation state driven by voice features.
 */
private class MouthState {
    var openAmount by mutableStateOf(0f)
    var width by mutableStateOf(0f)
    var height by mutableStateOf(0f)

    fun update(features: ai.blizi.feature.voice.VoiceFeatures) {
        val overall = features.overall
        val low = features.low
        val mid = features.mid
        val high = features.high

        // Overall openness from overall level
        val overallOpen = overall * 0.8f

        // Mouth shape based on voice characteristics
        val jawOpen = mid * 0.6f + overall * 0.4f
        val mouthWidth = 1.0f + high * 0.4f // wider for "EE"/"SS"
        val mouthRoundness = low * 0.5f // rounder for "OO"/"OH"

        openAmount = jawOpen
        width = mouthWidth
        height = jawOpen * (1.0f - mouthRoundness * 0.5f)
    }

    val currentScale: MouthScale
        get() = MouthScale(width, height)
}

/**
 * Color scheme for the orb face based on mood.
 */
private data class BliziFaceColors(
    val body: Color,
    val ring: Color,
    val eye: Color,
    val mouth: Color,
    val glow: Color,
)
