package ai.blizi.feature.orb

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import ai.blizi.core.common.BliziInfo
import ai.blizi.core.common.BliziMode
import ai.blizi.core.ui.theme.BliziPalette
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

// Item slots at the top of the scrolling column before the conversation/panel starts
// (the orb is fixed above the list, outside the scrolling area).
private const val THREAD_HEADER_INDEX = 2
private const val PREVIEW_PANEL_INDEX = 2

/**
 * Home screen: the photo-orb interface with voice, text and optional phone-tool execution.
 *
 * - The orb shows live states driven by the voice loop and the chat: idle at rest, listening
 *   while the microphone transcribes, thinking while NVIDIA is answering, executing while a tool runs, speaking while the
 *   reply is actually played on the speaker (driven by the real measured audio level), and error
 *   when a request, microphone or speech failure was reported. While nothing live is running the
 *   orb can still be tapped/chipped to preview all six states; previews are labelled "PREVIEW".
 * - Before the first message (or while previewing) the state preview panel is shown, as in
 *   Phase 2. Once a conversation starts, the thread replaces that panel and gains a "New chat"
 *   action; the composer at the bottom is always pinned and rises above the keyboard.
 * - The composer has a MIC button for voice input (permission is requested by the app layer),
 *   the text field, and the send button.
 */
@Composable
fun BliziInterfaceScreen(
    mode: BliziMode,
    isPreview: Boolean,
    timeState: State<Long>,
    audioLevel: () -> Float,
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures,
    setup: InterfaceSetup,
    addressName: String,
    hourOfDay: Int,
    chat: ChatUiState,
    pendingToolName: String?,
    pendingToolDescription: String?,
    onToolDecision: (allowed: Boolean, forSession: Boolean) -> Unit = { _, _ -> },
    onOrbTap: () -> Unit,
    onSelectMode: (BliziMode) -> Unit,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onMicTap: () -> Unit,
    onNewConversation: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = remember(mode) { modeVisuals(mode) }
    val liveListening = !isPreview && mode == BliziMode.LISTENING && chat.isListening
    val liveThinking = !isPreview && mode == BliziMode.THINKING && chat.isSending
    val liveExecuting = !isPreview && mode == BliziMode.EXECUTING && chat.isExecuting
    val liveSpeaking = !isPreview && mode == BliziMode.SPEAKING && chat.isSpeaking
    val liveError = !isPreview && mode == BliziMode.ERROR

    val message = when {
        isPreview -> previewBubbleCopy(mode)
        liveListening -> "Listening. Speak now, then tap MIC again to finish."
        liveExecuting -> "I am working with the phone now."
        liveThinking -> "One moment. I am working on a reply."
        liveSpeaking -> "Speaking the reply aloud."
        liveError -> "That did not work. The reason is in the conversation."
        else -> greetingCopy(setup, addressName, hourOfDay)
    }
    val bubbleTag = when {
        isPreview -> visuals.bubbleTag
        liveListening -> "BLIZI · LISTENING"
        liveExecuting -> "BLIZI · EXECUTING"
        liveThinking -> "BLIZI · THINKING"
        liveSpeaking -> "BLIZI · SPEAKING"
        liveError -> "BLIZI · ERROR"
        else -> "BLIZI"
    }

    val showConversation = !isPreview && chat.entries.isNotEmpty()
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val canSend = setup.hasNvidiaKey && !chat.isSending && !chat.isListening && chat.input.isNotBlank()
    val submit = {
        if (canSend) {
            // Close the keyboard so the orb and the new reply are visible while waiting.
            focusManager.clearFocus()
            onSend()
        }
    }

    val haptic = LocalHapticFeedback.current
    // Light tick when live voice listening begins (state previews stay silent).
    LaunchedEffect(liveListening) {
        if (liveListening) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Real typing tracking from the composer: the face gaze follows the caret while the user
    // types and relaxes back after 1.8s of inactivity or when the field loses focus.
    var isTyping by remember { mutableStateOf(false) }
    var composerFocused by remember { mutableStateOf(false) }
    var caret by remember { mutableIntStateOf(0) }
    var typingActivity by remember { mutableIntStateOf(0) }
    LaunchedEffect(typingActivity) {
        if (isTyping) {
            delay(1_800L)
            isTyping = false
        }
    }
    val typingLookAt = remember(caret) {
        val progress = (caret / 34f).coerceIn(0f, 1f)
        Offset(-0.78f + progress * 1.56f, 0.78f)
    }

    // Optional idle-only gaze nudge from device tilt. Registered only while resumed and
    // unregistered on pause/dispose; ignored unless idle, unfocused and not typing.
    var tiltGaze by remember { mutableStateOf(Offset.Zero) }
    val sensorActive by rememberUpdatedState(
        mode == BliziMode.IDLE && !isPreview && !isTyping && !composerFocused,
    )
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!sensorActive) {
                    if (tiltGaze != Offset.Zero) tiltGaze = Offset.Zero
                    return
                }
                val g = SensorManager.GRAVITY_EARTH
                val targetX = (-event.values[0] / g * 0.45f).coerceIn(-0.45f, 0.45f)
                val targetY = (-event.values[1] / g * 0.45f).coerceIn(-0.45f, 0.45f)
                // Low-pass filter so the gaze drifts smoothly instead of jittering.
                tiltGaze = Offset(
                    (tiltGaze.x * 0.85f + targetX * 0.15f).coerceIn(-0.45f, 0.45f),
                    (tiltGaze.y * 0.85f + targetY * 0.15f).coerceIn(-0.45f, 0.45f),
                )
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (accelerometer != null) {
                    sensorManager?.registerListener(
                        listener,
                        accelerometer,
                        SensorManager.SENSOR_DELAY_UI,
                    )
                }
                Lifecycle.Event.ON_PAUSE -> {
                    sensorManager?.unregisterListener(listener)
                    tiltGaze = Offset.Zero
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (accelerometer != null &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) {
            sensorManager?.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            sensorManager?.unregisterListener(listener)
        }
    }

    // Passive full-screen touch gaze: while a finger is down anywhere on the screen the face
    // looks toward it, then relaxes back after 1.4 s once released. Never consumes events.
    var touchGaze by remember { mutableStateOf(Offset.Zero) }
    var touchActive by remember { mutableStateOf(false) }
    var touchReleaseTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(touchReleaseTick) {
        if (!touchActive && touchGaze != Offset.Zero) {
            delay(1_400L)
            if (!touchActive) touchGaze = Offset.Zero
        }
    }
    val restingGaze = when {
        touchActive || touchGaze != Offset.Zero -> touchGaze
        mode == BliziMode.IDLE && !isPreview -> tiltGaze
        else -> Offset.Zero
    }
    val lookAt = if (isTyping) typingLookAt else restingGaze

    // Keep the newest message in view as the thread grows, the state panel in view while
    // previewing, and the top of the page when a conversation is cleared. The orb is fixed
    // at the top of the screen outside the scrolling area, so it is always visible; when
    // listening or speaking the orb remains in view, and when the task ends the newest message
    // returns to view.
    LaunchedEffect(
        showConversation,
        isPreview,
        chat.entries.size,
        chat.isSending,
        chat.isListening,
        chat.isSpeaking,
    ) {
        when {
            isPreview -> listState.animateScrollToItem(PREVIEW_PANEL_INDEX)
            liveListening || liveSpeaking -> Unit // orb is fixed at top, always visible; no need to scroll
            showConversation -> {
                val lastIndex = THREAD_HEADER_INDEX + chat.entries.size +
                    (if (chat.isSending) 1 else 0)
                listState.animateScrollToItem(lastIndex)
            }
            else -> listState.scrollToItem(0)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.00f to Color(0xFF050C14),
                        0.22f to Color(0xFF040A10),
                        0.34f to Color(0xFF03080D),
                        0.46f to Color(0xFF02070A),
                        0.60f to Color(0xFF010508),
                        1.00f to Color(0xFF010508),
                    ),
                ),
            )
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val active = event.changes.firstOrNull { it.pressed }
                        if (active != null && size.width > 0 && size.height > 0) {
                            val gx = (((active.position.x / size.width) - 0.5f) * 2.1f).coerceIn(-1f, 1f)
                            val gy = (((active.position.y / size.height) - 0.28f) * 1.9f).coerceIn(-1f, 1f)
                            touchGaze = Offset(gx, gy)
                            touchActive = true
                        } else if (touchActive) {
                            touchActive = false
                            touchReleaseTick++
                        }
                    }
                }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            HomeHeader(
                mode = mode,
                voiceFeatures = voiceFeatures,
                lookAt = lookAt,
                isTyping = isTyping,
                isPreview = isPreview,
                accent = visuals.accent,
                onOpenSettings = onOpenSettings,
                onOpenLogs = onOpenLogs,
            )

            // Orb is fixed at the top, above the scrolling messages area.
            // It stays in view at all times and never scrolls.
            OrbHero(
                mode = mode,
                isPreview = isPreview,
                timeState = timeState,
                audioLevel = audioLevel,
                voiceFeatures = voiceFeatures,
                setup = setup,
                onOrbTap = onOrbTap,
                lookAt = lookAt,
                isTyping = isTyping,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)  // fixed size per Phase 2 spec; matches reference photo proportion
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                // Orb item removed; only messages/bubbles/panel scroll below.
                item(key = "phase-label") {
                    Text(
                        text = if (isPreview) {
                            "STATE PREVIEW · PHASE ${BliziInfo.PHASE}"
                        } else {
                            "VOICE + TEXT · PHASE ${BliziInfo.PHASE} · PHONE CONTROL"
                        },
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 2.sp,
                        color = Color(0xFF6C8794),
                    )
                    Spacer(Modifier.height(9.dp))
                }

                item(key = "bubble") {
                    TaggedCard(
                        text = message,
                        tag = bubbleTag,
                        accent = visuals.accent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                }

                if (showConversation) {
                    item(key = "thread-header") {
                        ConversationHeader(onNewConversation = onNewConversation)
                    }
                    items(items = chat.entries, key = { "msg-${it.id}" }) { bubble ->
                        ChatBubbleRow(bubble)
                    }
                    if (chat.isSending) {
                        item(key = "thinking") {
                            ThinkingRow()
                        }
                    }
                } else {
                    item(key = "preview-panel") {
                        PreviewPanel(
                            mode = mode,
                            isPreview = isPreview,
                            onSelectMode = onSelectMode,
                        )
                    }
                }
            }

            ComposerBar(
                input = chat.input,
                onInputChange = onInputChange,
                onTyping = { newCaret ->
                    caret = newCaret
                    isTyping = true
                    typingActivity++
                },
                onFocusChange = { focused ->
                    composerFocused = focused
                    if (!focused) isTyping = false
                },
                onSend = submit,
                hasNvidiaKey = setup.hasNvidiaKey,
                isSending = chat.isSending,
                isListening = chat.isListening,
                canSend = canSend,
                onMicTap = onMicTap,
            )

            // Tool-approval dialog: overlays everything while the AI awaits a decision on an
            // ASK-permission tool call. Only the three buttons can resolve it; tapping the dim
            // does nothing so an in-progress call is never left hanging.
            if (pendingToolName != null) {
                ToolApprovalDialog(
                    toolName = pendingToolName,
                    description = pendingToolDescription,
                    onDecision = onToolDecision,
                )
            }
        }
    }
}

/**
 * Modal approval overlay for an ASK-permission tool call. Shows the tool name and description
 * and lets the user Allow, Deny, or Allow the tool for this session. Each button resolves the
 * pending [onToolDecision] and the view model clears the pending state.
 */
@Composable
private fun ToolApprovalDialog(
    toolName: String,
    description: String?,
    onDecision: (allowed: Boolean, forSession: Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB2000000)),
    ) {
        Column(
            modifier = Modifier
                .width(300.dp)
                .padding(horizontal = 16.dp)
                .align(Alignment.Center)
                .clip(shape)
                .background(Color(0xFF0A141C))
                .border(1.dp, Color(0xFF1F3D4D), shape),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Blizi wants to run a tool",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFDCEBF2),
            )
            Text(
                text = toolName,
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = BliziPalette.Cyan,
            )
            if (!description.isNullOrEmpty()) {
                Text(
                    text = description,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = Color(0xFF9DB4BF),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = { onDecision(false, false) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "DENY",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = Color(0xFFFF6B6B),
                    )
                }
                TextButton(
                    onClick = { onDecision(true, true) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "ALLOW FOR SESSION",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = Color(0xFF74B4CC),
                    )
                }
                TextButton(
                    onClick = { onDecision(true, false) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "ALLOW",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = BliziPalette.Cyan,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(
    mode: BliziMode,
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures,
    lookAt: Offset,
    isTyping: Boolean,
    isPreview: Boolean,
    accent: Color,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BliziOrbFace(
            voiceFeatures = voiceFeatures,
            mood = mode,
            size = 28.dp,
            lookAt = lookAt,
            isTyping = isTyping,
            isPreview = isPreview,
            accentOverride = accent,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "BLIZI",
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            letterSpacing = 5.sp,
            color = BliziPalette.Cyan,
        )
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(BliziPalette.Cyan),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "PHASE ${BliziInfo.PHASE}",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.4.sp,
            color = BliziPalette.OnSurfaceVariant,
        )
        Spacer(Modifier.width(4.dp))
        HeaderIconButton(
            icon = Icons.Filled.Settings,
            contentDescription = "Open settings",
            onClick = onOpenSettings,
        )
        HeaderIconButton(
            icon = Icons.AutoMirrored.Filled.List,
            contentDescription = "Open logs",
            onClick = onOpenLogs,
        )
    }
}

@Composable
private fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = BliziPalette.OnSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Dark HUD card with a coloured accent bar, a small monospace tag and the message text.
 * Used for the live speech bubble and for Blizi's conversation bubbles.
 */
@Composable
private fun TaggedCard(
    text: String,
    tag: String,
    accent: Color,
    modifier: Modifier = Modifier,
    background: Color = Color(0xE6061118),
    borderColor: Color = Color(0xFF1D3745),
    textColor: Color = Color(0xFFDCEBF2),
) {
    val shape = RoundedCornerShape(2.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .height(IntrinsicSize.Min),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(accent),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 13.dp, end = 14.dp, top = 10.dp, bottom = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = tag,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.5.sp,
                color = accent.copy(alpha = 0.92f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = text,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                color = textColor,
            )
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    val shape = RoundedCornerShape(2.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(Color(0xFF0A2230))
                .border(1.dp, Color(0xFF2A5A70), shape)
                .padding(horizontal = 13.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = "YOU",
                fontFamily = FontFamily.Monospace,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.5.sp,
                color = Color(0xFF74B4CC),
                maxLines = 1,
            )
            Text(
                text = text,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                color = Color(0xFFE6F4FA),
            )
        }
    }
}

@Composable
private fun ChatBubbleRow(bubble: ChatBubble) {
    when {
        bubble.isNotice -> TaggedCard(
            text = bubble.text,
            tag = "BLIZI · VOICE NOTICE",
            accent = Color(0xFFFFC24D),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp),
            background = Color(0xF0151208),
            borderColor = Color(0xFF4A3B1C),
            textColor = Color(0xFFF2E2BE),
        )
        bubble.speaker == ChatSpeaker.USER -> UserBubble(text = bubble.text)
        bubble.isError -> TaggedCard(
            text = bubble.text,
            tag = "BLIZI · NOT DELIVERED",
            accent = Color(0xFFFF6B6B),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp),
            background = Color(0xF01C0D10),
            borderColor = Color(0xFF5A2A2E),
            textColor = Color(0xFFFFD0D0),
        )
        else -> TaggedCard(
            text = bubble.text,
            tag = "BLIZI",
            accent = BliziPalette.Cyan,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp),
        )
    }
}

@Composable
private fun ConversationHeader(onNewConversation: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "CONVERSATION",
            modifier = Modifier.weight(1f),
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.6.sp,
            color = Color(0xFF7FA0AE),
        )
        TextButton(
            onClick = onNewConversation,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        ) {
            Text(
                text = "NEW CHAT",
                fontFamily = FontFamily.Monospace,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.2.sp,
                color = BliziPalette.Cyan.copy(alpha = 0.9f),
            )
        }
    }
}

@Composable
private fun ThinkingRow() {
    val shape = RoundedCornerShape(2.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp)
            .clip(shape)
            .background(Color(0x99061118))
            .border(1.dp, Color(0xFF3A3222), shape)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            color = Color(0xFFFFC24D),
            strokeWidth = 1.6.dp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "BLIZI · THINKING…",
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.4.sp,
            color = Color(0xFFFFC24D),
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Waiting for NVIDIA",
            fontSize = 12.5.sp,
            color = Color(0xFFB9A98A),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PreviewPanel(
    mode: BliziMode,
    isPreview: Boolean,
    onSelectMode: (BliziMode) -> Unit,
) {
    val shape = RoundedCornerShape(3.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .background(Color(0x99061118))
            .border(1.dp, Color(0xFF142C38), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "STATE PREVIEW",
                modifier = Modifier.weight(1f),
                fontFamily = FontFamily.Monospace,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.6.sp,
                color = Color(0xFF7FA0AE),
            )
            Text(
                text = "TAP ORB OR PICK ONE",
                fontFamily = FontFamily.Monospace,
                fontSize = 8.5.sp,
                letterSpacing = 1.1.sp,
                color = Color(0xFF4F6B78),
            )
        }

        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BliziMode.entries.chunked(3).forEach { rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowModes.forEach { candidate ->
                        ModeChip(
                            mode = candidate,
                            selected = candidate == mode,
                            visuals = modeVisuals(candidate),
                            onClick = { onSelectMode(candidate) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Text(
            text = stateSummary(mode, isPreview),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            color = Color(0xFF9DB4BF),
        )
        Text(
            text = stateFootnote(mode, isPreview),
            fontSize = 10.sp,
            lineHeight = 13.sp,
            color = Color(0xFF6C8794),
        )
    }
}

@Composable
private fun ModeChip(
    mode: BliziMode,
    selected: Boolean,
    visuals: ModeVisuals,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(2.dp)
    val borderColor = if (selected) visuals.accent.copy(alpha = 0.85f) else Color(0xFF1B3340)
    val background = if (selected) visuals.accent.copy(alpha = 0.15f) else Color(0xFF07131B)
    val textColor = if (selected) visuals.accent else Color(0xFF8AA3B0)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { contentDescription = "${mode.label} preview" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = mode.name,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            letterSpacing = 1.sp,
            maxLines = 1,
            color = textColor,
        )
    }
}

@Composable
private fun ComposerBar(
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    hasNvidiaKey: Boolean,
    isSending: Boolean,
    isListening: Boolean,
    canSend: Boolean,
    onMicTap: () -> Unit,
    onTyping: (caret: Int) -> Unit = {},
    onFocusChange: (Boolean) -> Unit = {},
) {
    val fieldShape = RoundedCornerShape(2.dp)
    val focusRequester = remember { FocusRequester() }
    val fieldInteraction = remember { MutableInteractionSource() }
    val fieldEnabled = hasNvidiaKey && !isListening
    // TextFieldValue keeps the caret position locally so the orb face can follow typing.
    // The text itself stays hoisted: chat.input is the single source of truth.
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(input, selection = TextRange(input.length)))
    }
    LaunchedEffect(input) {
        if (fieldValue.text != input) {
            fieldValue = TextFieldValue(input, selection = TextRange(input.length))
        }
    }
    val micEnabled = hasNvidiaKey && !isSending
    val micBg = when {
        isListening -> Color(0xFF2B1418)
        micEnabled -> Color(0xFF0C2634)
        else -> Color(0xFF061119)
    }
    val micBorder = when {
        isListening -> Color(0xFFFF6B6B).copy(alpha = 0.85f)
        micEnabled -> BliziPalette.Cyan.copy(alpha = 0.75f)
        else -> Color(0xFF1F3D4D)
    }
    val micTint = when {
        isListening -> Color(0xFFFF8A8A)
        micEnabled -> BliziPalette.Cyan
        else -> BliziPalette.Cyan.copy(alpha = 0.35f)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(fieldShape)
                    .background(micBg)
                    .border(width = 1.dp, color = micBorder, shape = fieldShape)
                    .clickable(enabled = micEnabled, role = Role.Button, onClick = onMicTap)
                    .semantics {
                        contentDescription = if (isListening) "Stop voice input" else "Start voice input"
                        stateDescription = when {
                            isListening -> "Listening"
                            !hasNvidiaKey -> "Needs an NVIDIA key"
                            isSending -> "Busy thinking"
                            else -> "Idle"
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                MicGlyph(tint = micTint, modifier = Modifier.size(20.dp))
            }
            BasicTextField(
                value = fieldValue,
                onValueChange = { updated ->
                    val textChanged = updated.text != input
                    fieldValue = updated
                    if (textChanged) onInputChange(updated.text)
                    onTyping(updated.selection.end)
                },
                enabled = fieldEnabled,
                singleLine = true,
                textStyle = TextStyle(
                    color = Color(0xFFDCEBF2),
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                ),
                cursorBrush = SolidColor(BliziPalette.Cyan),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .focusRequester(focusRequester)
                    .onFocusChanged { onFocusChange(it.isFocused) },
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(fieldShape)
                            .background(Color(0xFF061119))
                            .border(
                                width = 1.dp,
                                color = if (canSend || isSending || isListening) {
                                    Color(0xFF2A5A70)
                                } else {
                                    Color(0xFF1F3D4D)
                                },
                                shape = fieldShape,
                            )
                            // Taps anywhere in the field focus it; the core text field itself
                            // only covers the text line, so without this most taps would miss.
                            .clickable(
                                interactionSource = fieldInteraction,
                                indication = null,
                                enabled = fieldEnabled,
                                onClick = { focusRequester.requestFocus() },
                            )
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (fieldValue.text.isEmpty()) {
                            Text(
                                text = when {
                                    isListening -> "Listening…"
                                    hasNvidiaKey -> "Message Blizi…"
                                    else -> "Add an NVIDIA key in Settings"
                                },
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = Color(0xFF587481),
                            )
                        }
                        innerTextField()
                    }
                },
            )
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(fieldShape)
                    .background(if (canSend) Color(0xFF0C2634) else Color(0xFF061119))
                    .border(
                        width = 1.dp,
                        color = if (canSend) {
                            BliziPalette.Cyan.copy(alpha = 0.75f)
                        } else {
                            Color(0xFF2A5A70)
                        },
                        shape = fieldShape,
                    )
                    .clickable(enabled = canSend, role = Role.Button, onClick = onSend)
                    .semantics { contentDescription = "Send message" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = if (canSend) BliziPalette.Cyan else BliziPalette.Cyan.copy(alpha = 0.35f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = "PHASE ${BliziInfo.PHASE} · VOICE + TEXT · PHONE CONTROL",
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            fontFamily = FontFamily.Monospace,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            maxLines = 1,
            color = Color(0xFF4F6B78),
        )
        Spacer(Modifier.height(7.dp))
    }
}

/** Small drawn microphone glyph for the voice button (no icon font dependency). */
@Composable
private fun MicGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()
        val headW = w * 0.30f
        val headH = h * 0.48f
        drawRoundRect(
            color = tint,
            topLeft = Offset((w - headW) / 2f, h * 0.08f),
            size = Size(headW, headH),
            cornerRadius = CornerRadius(headW / 2f, headW / 2f),
        )
        drawArc(
            color = tint,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.24f),
            size = Size(w * 0.60f, h * 0.56f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.80f),
            end = Offset(w * 0.5f, h * 0.93f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.33f, h * 0.93f),
            end = Offset(w * 0.67f, h * 0.93f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
