package ai.blizi.feature.orb

import ai.blizi.core.common.BliziInfo
import ai.blizi.core.common.BliziMode
import ai.blizi.core.common.OrbDynamics
import ai.blizi.core.common.OrbScan
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Hero section of the home screen: the layered photo orb, its state-reactive animation,
 * ring labels and the tap prompt. The photo layers are the user's reference picture,
 * separated by radius; everything added here is animation on top (glow, rings overlays,
 * particles, scan lines, parallax) or Compose text.
 */
@Composable
fun OrbHero(
    mode: BliziMode,
    isPreview: Boolean,
    timeState: State<Long>,
    audioLevel: () -> Float,
    setup: InterfaceSetup,
    onOrbTap: () -> Unit,
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures = { ai.blizi.feature.voice.VoiceFeatures.ZERO },
    lookAt: Offset = Offset.Zero,
    isTyping: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val visuals = remember(mode) { modeVisuals(mode) }
    val prompt = when {
        isPreview -> "TAP THE ORB TO CYCLE PREVIEW"
        mode == BliziMode.LISTENING -> "LISTENING · TAP MIC TO FINISH"
        mode == BliziMode.THINKING -> "WAITING FOR NVIDIA…"
        mode == BliziMode.SPEAKING -> "SPEAKING ALOUD"
        mode == BliziMode.ERROR -> "TAP THE ORB TO DISMISS ERROR"
        else -> "TAP THE ORB TO CYCLE PREVIEW"
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentAudioLevel by rememberUpdatedState(audioLevel)
    val smoothedLevel = remember { mutableFloatStateOf(0f) }
    // Meta rows grow with the system font scale so large accessibility text is never clipped.
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)

    // Smooths the raw 0..1 audio level for the speaking animation. Only runs while speaking
    // and only while the screen is on / Blizi is resumed. The level is measured from the audio
    // actually being played (preview states use the synthetic envelope instead).
    LaunchedEffect(mode, lifecycleOwner) {
        if (mode != BliziMode.SPEAKING) {
            smoothedLevel.floatValue = 0f
            return@LaunchedEffect
        }
        var level = smoothedLevel.floatValue
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                level = OrbDynamics.smoothLevel(level, currentAudioLevel())
                smoothedLevel.floatValue = level
                delay(OrbDynamics.FRAME_INTERVAL_MS)
            }
        }
    }

    val parallax = remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Matches the reference photo's proportions: the outer dial spans ~58% of the screen width.
        val orbSize = (maxWidth * 0.60f).coerceAtMost(300.dp)
        val topMetaHeight = (18f * fontScale).dp
        val stateRowHeight = (16f * fontScale).dp
        val promptHeight = (22f * fontScale).dp
        val stageHeight = topMetaHeight + orbSize + 4.dp + stateRowHeight + 6.dp + promptHeight

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(stageHeight),
        ) {
            // Backdrop behind the orb: photo-matched halo, state-coloured glow and drifting dust.
            Canvas(modifier = Modifier.matchParentSize().clipToBounds()) {
                val t = timeState.value / 1_000_000_000f
                val level = if (mode == BliziMode.SPEAKING) smoothedLevel.floatValue else 0f
                val orbSizePx = with(density) { orbSize.toPx() }
                val center = Offset(size.width / 2f, topMetaHeight.toPx() + orbSizePx / 2f)
                val drift = sin(t * 0.55f) * 0.35f
                val shiftX = (parallax.value.x + drift) * 3.2.dp.toPx()
                val shiftY = (parallax.value.y + cos(t * 0.47f) * 0.25f) * 3.2.dp.toPx()
                val haloCenter = center + Offset(-shiftX * 0.8f, -shiftY * 0.8f)
                val radius = orbSizePx * 0.72f

                // Static halo colours are sampled from the photo around the dial so the
                // masked orb layers melt into the screen background.
                drawRect(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to Color(0xFF12303F),
                            0.26f to Color(0xFF102C3A),
                            0.42f to Color(0xFF0E2634),
                            0.54f to Color(0xFF06131D),
                            0.69f to Color(0xFF051017),
                            0.88f to Color(0xFF040A10),
                            1.00f to Color(0x00040A10),
                        ),
                        center = haloCenter,
                        radius = radius,
                    ),
                    size = size,
                )

                // State-coloured glow pulse.
                val glow = OrbDynamics.glowStrength(mode, t, level)
                val accentStrength = (0.08f + 0.18f * glow).coerceIn(0f, 0.30f)
                drawRect(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to visuals.glow.copy(alpha = accentStrength),
                            0.50f to visuals.glow.copy(alpha = accentStrength * 0.55f),
                            0.78f to visuals.glow.copy(alpha = 0f),
                        ),
                        center = haloCenter,
                        radius = radius * 1.03f,
                    ),
                    size = size,
                    blendMode = BlendMode.Screen,
                )

                // Drifting dust particles; they shift opposite to the foreground for parallax.
                val dustAlpha = OrbDynamics.particleAlpha(mode)
                val dustSpeed = OrbDynamics.particleSpeed(mode)
                for (p in DustParticles) {
                    val x = (p.x + 0.025f * sin(t * 0.32f + p.phase)) * size.width -
                        shiftX * 1.8f * (0.4f + p.speed)
                    val y = fract(p.y - t * dustSpeed * p.speed) * size.height -
                        shiftY * 1.8f * (0.4f + p.speed)
                    val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(t * p.twinkle + p.phase)).pow(2)
                    drawCircle(
                        color = visuals.accent.copy(alpha = dustAlpha * twinkle * 0.55f),
                        radius = p.sizeDp.dp.toPx(),
                        center = Offset(x, y),
                    )
                }
            }

            Column(modifier = Modifier.matchParentSize()) {
                // Top meta row: mirrors the small labels above the ring in the reference.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(topMetaHeight)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MetaLabel(text = "SYS · ${BliziInfo.PHASE.toString().padStart(2, '0')}")
                    Spacer(Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (setup.isComplete) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error),
                    )
                    Spacer(Modifier.width(6.dp))
                    MetaLabel(
                        text = if (setup.isComplete) "SETUP · READY" else "SETUP · NEEDED",
                        color = if (setup.isComplete) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(orbSize),
                    contentAlignment = Alignment.Center,
                ) {
                    OrbWithGestures(
                        mode = mode,
                        isPreview = isPreview,
                        orbSize = orbSize,
                        timeState = timeState,
                        smoothedLevel = smoothedLevel,
                        parallax = parallax,
                        visuals = visuals,
                        onTap = onOrbTap,
                        voiceFeatures = voiceFeatures,
                        lookAt = lookAt,
                        isTyping = isTyping,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(stateRowHeight)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MetaLabel(
                        text = "STATE · ${mode.name}",
                        color = visuals.accent.copy(alpha = 0.92f),
                    )
                    Spacer(Modifier.weight(1f))
                    MetaLabel(text = "v${BliziInfo.VERSION}")
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = prompt,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(promptHeight),
                    textAlign = TextAlign.Center,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.8.sp,
                    maxLines = 1,
                    color = visuals.accent.copy(alpha = 0.92f),
                )
            }
        }
    }
}

@Composable
private fun MetaLabel(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text(
        text = text,
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.2.sp,
        maxLines = 1,
        color = color,
    )
}

/**
 * The orb itself: three photo layers from the reference image, animated rotations/parallax
 * and the foreground effect layer. Drag anywhere on the orb for parallax; release springs
 * back. A tap cycles the preview state.
 */
@Composable
private fun OrbWithGestures(
    mode: BliziMode,
    isPreview: Boolean,
    orbSize: androidx.compose.ui.unit.Dp,
    timeState: State<Long>,
    smoothedLevel: FloatState,
    parallax: MutableState<Offset>,
    visuals: ModeVisuals,
    onTap: () -> Unit,
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures = { ai.blizi.feature.voice.VoiceFeatures.ZERO },
    lookAt: Offset = Offset.Zero,
    isTyping: Boolean = false,
) {
    val dialPainter = painterResource(R.drawable.blizi_orb_dial)
    val arcsPainter = painterResource(R.drawable.blizi_orb_arcs)
    val corePainter = painterResource(R.drawable.blizi_orb_core)
    val colorFilter = remember(mode) { orbColorFilter(mode) }
    val layerAlpha = OrbDynamics.orbAlpha(mode)
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentTap = rememberUpdatedState(onTap)
    val currentMode = rememberUpdatedState(mode)
    val haptic = LocalHapticFeedback.current
    val currentHaptic = rememberUpdatedState(haptic)
    // Single tap entry point for both the orb gesture handler and the face's own click:
    // a light tick plus the caller's tap action (which also drives the face's squint).
    val performTap: () -> Unit = {
        currentHaptic.value.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        currentTap.value()
    }
    val settleJob = remember { mutableStateOf<Job?>(null) }
    val description = remember(mode, isPreview) {
        if (isPreview) {
            "Blizi orb, ${mode.label} preview. Tap to cycle preview states."
        } else {
            "Blizi orb, ${mode.label}."
        }
    }
    val tapLabel = if (!isPreview && mode == BliziMode.ERROR) "Dismiss error" else "Cycle preview states"
    val density = LocalDensity.current
    val maxDragPx = with(density) { 10.dp.toPx() }

    // Springs the parallax offset back to rest. The settle only advances while RESUMED; if the
    // app is paused mid-spring the block re-runs on resume from whatever offset is left.
    fun springBack() {
        settleJob.value?.cancel()
        settleJob.value = scope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val start = parallax.value
                if (start != Offset.Zero) {
                    animate(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ) { value, _ ->
                        parallax.value = start * (1f - value)
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .size(orbSize)
            .semantics {
                contentDescription = description
                role = Role.Button
                onClick(label = tapLabel) {
                    performTap()
                    true
                }
            }
            .pointerInput(maxDragPx) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var total = Offset.Zero
                    var dragging = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (!dragging && !change.isConsumed && total.getDistance() < viewConfiguration.touchSlop) {
                                    performTap()
                                }
                                // A tap during a spring-back must not leave the orb stuck off-centre.
                                if (dragging || parallax.value != Offset.Zero) {
                                    dragging = false
                                    springBack()
                                }
                                change.consume()
                                break
                            }
                            val delta = change.positionChange()
                            total += delta
                            if (!dragging && total.getDistance() > viewConfiguration.touchSlop) {
                                dragging = true
                                settleJob.value?.cancel()
                            }
                            if (dragging) {
                                parallax.value = clampUnit(total / maxDragPx)
                                change.consume()
                            }
                        }
                    } finally {
                        if (dragging) {
                            dragging = false
                            springBack()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Layer 1 (back): outer tick dial. Rotates and takes the strongest parallax shift.
        Image(
            painter = dialPainter,
            contentDescription = null,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val t = timeState.value / 1_000_000_000f
                    val level = if (currentMode.value == BliziMode.SPEAKING) smoothedLevel.floatValue else 0f
                    val p = parallax.value
                    val drift = sin(t * 0.55f) * 0.35f
                    val shiftX = (p.x + drift) * 3.2.dp.toPx()
                    val shiftY = (p.y + cos(t * 0.47f) * 0.25f) * 3.2.dp.toPx()
                    translationX = -shiftX
                    translationY = -shiftY
                    rotationZ = OrbDynamics.dialAngleDeg(currentMode.value, t)
                    val scale = OrbDynamics.clusterScale(currentMode.value, t, level)
                    scaleX = scale
                    scaleY = scale
                    alpha = layerAlpha
                    transformOrigin = TransformOrigin.Center
                },
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
        )

        // Layer 2 (middle): glowing arc ring, rotating the other way at its own speed.
        Image(
            painter = arcsPainter,
            contentDescription = null,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val t = timeState.value / 1_000_000_000f
                    val level = if (currentMode.value == BliziMode.SPEAKING) smoothedLevel.floatValue else 0f
                    val p = parallax.value
                    val drift = sin(t * 0.55f) * 0.35f
                    val shiftX = (p.x + drift) * 3.2.dp.toPx()
                    val shiftY = (p.y + cos(t * 0.47f) * 0.25f) * 3.2.dp.toPx()
                    translationX = -shiftX * 0.35f
                    translationY = -shiftY * 0.35f
                    rotationZ = OrbDynamics.arcAngleDeg(currentMode.value, t)
                    val scale = OrbDynamics.clusterScale(currentMode.value, t, level)
                    scaleX = scale
                    scaleY = scale
                    alpha = layerAlpha
                    transformOrigin = TransformOrigin.Center
                },
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
        )

        // Layer 3 (front): the orb core with the baked-in BLIZI wordmark. Breathes, never spins.
        Image(
            painter = corePainter,
            contentDescription = null,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val t = timeState.value / 1_000_000_000f
                    val level = if (currentMode.value == BliziMode.SPEAKING) smoothedLevel.floatValue else 0f
                    val p = parallax.value
                    val drift = sin(t * 0.55f) * 0.35f
                    val shiftX = (p.x + drift) * 3.2.dp.toPx()
                    val shiftY = (p.y + cos(t * 0.47f) * 0.25f) * 3.2.dp.toPx()
                    translationX = shiftX * 0.55f
                    translationY = shiftY * 0.55f
                    rotationZ = 0f
                    val scale = OrbDynamics.clusterScale(currentMode.value, t, level)
                    scaleX = scale
                    scaleY = scale
                    // Dimmed so the animated face layered on top reads clearly.
                    alpha = layerAlpha * 0.34f
                    transformOrigin = TransformOrigin.Center
                },
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
        )

        // Animated face overlay: blinking eyes, gaze tracking and voice-driven mouth morphing.
        // Placed BEFORE foreground effects so scan lines and overlays don't cut across the eyes.
        // Centered inside the orb, above the dimmed core photo.
        BliziOrbFace(
            voiceFeatures = voiceFeatures,
            mood = mode,
            size = orbSize * 0.44f,
            lookAt = lookAt,
            isTyping = isTyping,
            isPreview = isPreview,
            accentOverride = visuals.accent,
            onClick = performTap,
        )

        // Foreground effects: state tint, scan lines, sweep, audio bars, ripples, error pulse.
        // Clipped to the orb box so the moving scan band and effects never bleed onto text rows.
        Canvas(modifier = Modifier.matchParentSize().clipToBounds()) {
            val t = timeState.value / 1_000_000_000f
            val level = if (mode == BliziMode.SPEAKING) smoothedLevel.floatValue else 0f
            drawOrbOverlay(
                mode = mode,
                seconds = t,
                level = level,
                visuals = visuals,
                center = center,
                minDim = size.minDimension,
            )
        }
    }
}

/**
 * Foreground animation layer drawn over the photo layers. Nothing here replaces the photo;
 * these are additive glows, thin lines and state markers.
 */
private fun DrawScope.drawOrbOverlay(
    mode: BliziMode,
    seconds: Float,
    level: Float,
    visuals: ModeVisuals,
    center: Offset,
    minDim: Float,
) {
    val s = minDim
    val c = center
    val accent = visuals.accent
    val glow = OrbDynamics.glowStrength(mode, seconds, level)

    // Subtle state colour wash over the orb disc (idle stays untouched photo colours).
    val tintAlpha = when (mode) {
        BliziMode.IDLE -> 0f
        BliziMode.LISTENING -> 0.07f * glow
        BliziMode.THINKING -> 0.17f * glow
        BliziMode.SPEAKING -> 0.05f + 0.09f * level
        BliziMode.EXECUTING -> 0.15f * glow
        BliziMode.ERROR -> 0.22f + 0.06f * glow
    }
    if (tintAlpha > 0f) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    visuals.glow.copy(alpha = tintAlpha.coerceIn(0f, 0.34f)),
                    visuals.glow.copy(alpha = tintAlpha * 0.6f),
                    Color.Transparent,
                ),
                center = c,
                radius = s * 0.36f,
            ),
            radius = s * 0.36f,
            center = c,
        )
    }

    // Fine horizontal scan lines and the moving scan band live on a dedicated layer that is
    // clipped to the orb's circle and faded softly at the rim. Nothing is painted in the
    // square corners of the orb box, so the scan effect always follows the circular orb.
    val scanRadius = OrbScan.radius(s)
    val scanDisc = Rect(c.x - scanRadius, c.y - scanRadius, c.x + scanRadius, c.y + scanRadius)
    drawIntoCanvas { canvas ->
        canvas.saveLayer(scanDisc, Paint())
        clipPath(Path().apply { addOval(scanDisc) }) {
            // Fine horizontal scan lines across the orb disc.
            val lineColor = accent.copy(alpha = 0.04f)
            val step = 4.dp.toPx()
            var y = c.y - scanRadius + step
            while (y < c.y + scanRadius) {
                drawLine(lineColor, Offset(c.x - scanRadius, y), Offset(c.x + scanRadius, y), strokeWidth = 1f)
                y += step
            }

            // A single soft scan band moving down the orb; speed differs by state.
            val scanPos = OrbDynamics.scanPosition(mode, seconds)
            val bandHeight = OrbScan.bandHeight(s)
            val bandCenter = -bandHeight + (s + bandHeight * 2f) * scanPos
            val scanAlpha = OrbDynamics.scanAlpha(mode)
            val bandTop = bandCenter - bandHeight / 2f
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        accent.copy(alpha = scanAlpha * 0.5f),
                        accent.copy(alpha = scanAlpha),
                        Color.Transparent,
                    ),
                    startY = bandTop,
                    endY = bandTop + bandHeight,
                ),
                topLeft = Offset(c.x - scanRadius, bandTop),
                size = Size(scanRadius * 2f, bandHeight),
            )
        }
        // Radial mask: keep the centre untouched, fade to transparent toward the rim. Using
        // DstIn on the layer softens both the scan lines and the band edges into the circle.
        drawCircle(
            brush = Brush.radialGradient(
                *ScanEdgeMaskStops,
                center = c,
                radius = scanRadius,
            ),
            radius = scanRadius,
            center = c,
            blendMode = BlendMode.DstIn,
        )
        canvas.restore()
    }

    when (mode) {
        BliziMode.IDLE -> Unit

        BliziMode.LISTENING -> {
            // Three ripple rings born at the orb edge and dissolving outward.
            for (i in 0 until 3) {
                val progress = OrbDynamics.rippleProgress(mode, seconds, i, 3) ?: continue
                val radius = s * (0.285f + 0.225f * progress)
                val alpha = (1f - progress).pow(2) * 0.55f
                drawCircle(
                    color = accent.copy(alpha = alpha),
                    radius = radius,
                    center = c,
                    style = Stroke(width = (1.0f + 1.8f * (1f - progress)).dp.toPx()),
                )
            }
        }

        BliziMode.THINKING -> {
            // Fast radar highlight sweeping around the ring gap.
            val sweep = OrbDynamics.sweepDegrees(mode, seconds) ?: 0f
            rotate(degrees = sweep, pivot = c) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        colorStops = arrayOf(
                            0.00f to Color.Transparent,
                            0.30f to accent.copy(alpha = 0f),
                            0.50f to accent.copy(alpha = 0.62f),
                            0.70f to accent.copy(alpha = 0f),
                            1.00f to Color.Transparent,
                        ),
                        center = c,
                    ),
                    radius = s * 0.405f,
                    center = c,
                    style = Stroke(width = s * 0.06f),
                )
            }
        }

        BliziMode.SPEAKING -> {
            // Circular equalizer around the central orb: every bar is driven by the audio level.
            val bars = 44
            val inner = s * 0.172f
            val barWidth = s * 0.0115f
            for (i in 0 until bars) {
                val amplitude = OrbDynamics.audioBarLevel(i, bars, seconds, level)
                val angle = -PI / 2.0 + 2.0 * PI * i / bars
                val dir = Offset(cos(angle).toFloat(), sin(angle).toFloat())
                val outer = inner + s * (0.010f + 0.082f * amplitude)
                drawLine(
                    color = Color(0xFFEFFDFF).copy(alpha = 0.36f + 0.58f * amplitude),
                    start = c + dir * inner,
                    end = c + dir * outer,
                    strokeWidth = barWidth,
                    cap = StrokeCap.Round,
                )
            }
        }

        BliziMode.EXECUTING -> {
            // A bright comet arc stepping around the outer ring.
            val start = OrbDynamics.progressStartDeg(mode, seconds) ?: 0f
            val ringRadius = s * 0.432f
            val sweepAngle = 82f
            drawArc(
                color = accent.copy(alpha = 0.88f),
                startAngle = start,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = Offset(c.x - ringRadius, c.y - ringRadius),
                size = Size(ringRadius * 2f, ringRadius * 2f),
                style = Stroke(width = s * 0.014f, cap = StrokeCap.Round),
            )
            val endRad = Math.toRadians((start + sweepAngle).toDouble())
            val head = c + Offset(cos(endRad).toFloat(), sin(endRad).toFloat()) * ringRadius
            drawCircle(color = Color(0xFFE6EAFF), radius = s * 0.016f, center = head)
        }

        BliziMode.ERROR -> {
            // Slow red pulse ring and a red wash over the core.
            val pulse = 0.5f + 0.5f * sin(seconds * 2.4f)
            drawCircle(
                color = accent.copy(alpha = 0.28f + 0.22f * pulse),
                radius = s * (0.385f + 0.02f * pulse),
                center = c,
                style = Stroke(width = s * 0.012f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFFF3B3B).copy(alpha = 0.22f),
                        Color(0xFFFF3B3B).copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = c,
                    radius = s * 0.32f,
                ),
                radius = s * 0.32f,
                center = c,
            )
        }
    }
}

/** Radial DstIn mask stops for the scan layer: opaque in the middle, smooth fade to the rim. */
private val ScanEdgeMaskStops: Array<Pair<Float, Color>> = buildList {
    add(0f to Color.Black)
    add(OrbScan.EDGE_SOLID_FRACTION to Color.Black)
    for (i in 1..OrbScan.EDGE_MASK_STEPS) {
        val t = i / OrbScan.EDGE_MASK_STEPS.toFloat()
        val fraction = OrbScan.EDGE_SOLID_FRACTION + (1f - OrbScan.EDGE_SOLID_FRACTION) * t
        add(fraction to Color.Black.copy(alpha = OrbScan.edgeAlpha(fraction)))
    }
}.toTypedArray()

private fun clampUnit(raw: Offset): Offset {
    val distance = raw.getDistance()
    return if (distance > 1f) raw / distance else raw
}

private fun fract(value: Float): Float = value - floor(value)

private data class DustParticle(
    val x: Float,
    val y: Float,
    val sizeDp: Float,
    val speed: Float,
    val phase: Float,
    val twinkle: Float,
)

private val DustParticles: List<DustParticle> = run {
    val random = Random(0x0B1121)
    List(30) {
        DustParticle(
            x = 0.04f + random.nextFloat() * 0.92f,
            y = 0.03f + random.nextFloat() * 0.94f,
            sizeDp = 0.6f + random.nextFloat() * 1.3f,
            speed = 0.55f + random.nextFloat() * 0.9f,
            phase = random.nextFloat() * (2f * PI.toFloat()),
            twinkle = 0.7f + random.nextFloat() * 1.8f,
        )
    }
}
