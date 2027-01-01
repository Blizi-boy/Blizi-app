package ai.blizi.feature.orb

import ai.blizi.core.common.BliziMode
import ai.blizi.core.common.OrbDynamics
import ai.blizi.core.common.OrbScan
import ai.blizi.feature.voice.VoiceFeatures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.util.Calendar
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val NO_PREVIEW = -1

/**
 * Host for [BliziInterfaceScreen].
 *
 * Live state: the orb is IDLE at rest; LISTENING while the microphone is transcribing;
 * THINKING while a reply is being fetched from NVIDIA; EXECUTING while a tool is running;
 * SPEAKING while the reply is actually being
 * played aloud (the equalizer and glow are driven by [voiceLevel], the real measured output level);
 * and ERROR if a request, microphone or speech failure was reported. The six-state preview is
 * still available by tapping the orb or picking a chip while nothing live is running: preview
 * states are labelled "PREVIEW" and make no network call. Starting a voice or text request leaves
 * preview and shows the real live state.
 */
@Composable
fun BliziHomeRoute(
    setup: InterfaceSetup,
    addressName: String,
    chat: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onNewConversation: () -> Unit,
    onClearError: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    voiceLevel: () -> Float = { 0f },
    voiceFeatures: () -> ai.blizi.feature.voice.VoiceFeatures = { ai.blizi.feature.voice.VoiceFeatures.ZERO },
    onMicTap: () -> Unit = {},
    onOrbStateChanged: (BliziMode, Boolean) -> Unit = { _, _ -> },
    /** Invoked by the approval dialog with the user's decision on a pending tool call. */
    onToolDecision: (allowed: Boolean, forSession: Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    // -1 means "not previewing": the orb follows the real conversation and voice state.
    var previewOrdinal by rememberSaveable { mutableIntStateOf(NO_PREVIEW) }
    val previewMode = BliziMode.entries.getOrNull(previewOrdinal)
    val previewLevel = remember { mutableFloatStateOf(0f) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var hourOfDay by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }

    // Keeps the greeting honest when the app stays open across noon or evening: re-checks the
    // clock on every resume and once a minute while resumed. Same-value writes do not recompose.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                delay(60_000L)
            }
        }
    }

    val liveListening = chat.isListening
    val liveExecuting = chat.isSending && chat.isExecuting
    val liveThinking = chat.isSending && !chat.isExecuting
    val liveSpeaking = chat.isSpeaking && !liveListening && !chat.isSending
    val busy = liveListening || liveExecuting || liveThinking || liveSpeaking

    val mode = when {
        liveListening -> BliziMode.LISTENING
        liveExecuting -> BliziMode.EXECUTING
        liveThinking -> BliziMode.THINKING
        previewMode != null -> previewMode
        liveSpeaking -> BliziMode.SPEAKING
        chat.lastError != null -> BliziMode.ERROR
        else -> BliziMode.IDLE
    }
    val isPreview = previewMode != null && !busy

    // Synthetic 0..1 speech envelope for the speaking PREVIEW only. Live speech uses the real
    // measured audio level from the view model. Preview stops with the lifecycle (screen off /
    // backgrounded), so nothing consumes CPU while the phone is idle.
    LaunchedEffect(mode, isPreview, lifecycleOwner) {
        if (mode != BliziMode.SPEAKING || !isPreview) {
            previewLevel.floatValue = 0f
            return@LaunchedEffect
        }
        var elapsed = 0f
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                previewLevel.floatValue = OrbDynamics.previewLevel(elapsed)
                delay(OrbDynamics.FRAME_INTERVAL_MS)
                elapsed += OrbDynamics.FRAME_INTERVAL_MS / 1000f
            }
        }
    }

    // Stable lambda so the orb's smoothing effect is not restarted by recomposition. While a
    // preview state is selected the preview envelope feeds the orb; otherwise the real level
    // measured from the audio being spoken is used (0 when nothing is audible).
    val latestVoiceLevel = rememberUpdatedState(voiceLevel)
    val audioLevel = remember {
        {
            if (previewOrdinal != NO_PREVIEW) previewLevel.floatValue else latestVoiceLevel.value()
        }
    }
    val timeState = rememberOrbTime()

    // Logs real changes of what the orb is showing: preview states vs live states. The initial
    // idle state and same-state taps are not logged.
    var loggedState by remember { mutableStateOf<Pair<BliziMode, Boolean>?>(null) }
    LaunchedEffect(mode, isPreview) {
        val current = mode to isPreview
        val previous = loggedState
        loggedState = current
        if (previous != null && previous != current) onOrbStateChanged(mode, isPreview)
    }

    val clearError = { if (chat.lastError != null) onClearError() }

    val selectMode: (BliziMode) -> Unit = { next ->
        if (!busy) {
            clearError()
            previewOrdinal = if (next == BliziMode.IDLE) NO_PREVIEW else next.ordinal
        }
    }

    val orbTap: () -> Unit = {
        if (!busy) {
            if (chat.lastError != null && previewMode == null) {
                // Dismiss a live error and return to the resting orb.
                clearError()
            } else {
                val next = (previewMode ?: BliziMode.IDLE).next()
                clearError()
                previewOrdinal = if (next == BliziMode.IDLE) NO_PREVIEW else next.ordinal
            }
        }
    }

    val sendMessage: () -> Unit = {
        if (!chat.isSending && !chat.isListening && chat.input.isNotBlank() && setup.hasNvidiaKey) {
            // A real request takes over from any preview animation.
            previewOrdinal = NO_PREVIEW
            onSend()
        }
    }

    // A real microphone session always leaves preview so LISTENING reflects what is happening.
    val micTap: () -> Unit = {
        previewOrdinal = NO_PREVIEW
        onMicTap()
    }

    // A new conversation is allowed at any time; while busy it also cancels the request,
    // microphone and speech in the view model, and the orb returns to live idle.
    val newConversation: () -> Unit = {
        previewOrdinal = NO_PREVIEW
        onNewConversation()
    }

    BliziInterfaceScreen(
        mode = mode,
        isPreview = isPreview,
        timeState = timeState,
        audioLevel = audioLevel,
        setup = setup,
        addressName = addressName,
        hourOfDay = hourOfDay,
        chat = chat,
        pendingToolName = chat.pendingToolName,
        pendingToolDescription = chat.pendingToolDescription,
        onToolDecision = onToolDecision,
        onOrbTap = orbTap,
        voiceFeatures = voiceFeatures,
        onSelectMode = selectMode,
        onInputChange = onInputChange,
        onSend = sendMessage,
        onMicTap = micTap,
        onNewConversation = newConversation,
        onOpenSettings = onOpenSettings,
        onOpenLogs = onOpenLogs,
        modifier = modifier,
    )
}
