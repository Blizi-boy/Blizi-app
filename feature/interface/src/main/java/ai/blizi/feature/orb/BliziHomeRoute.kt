package ai.blizi.feature.orb

import ai.blizi.core.common.BliziMode
import ai.blizi.core.common.OrbDynamics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
 * Live state (Phase 3): the orb is IDLE at rest, turns THINKING while a chat reply is being
 * fetched from NVIDIA, returns to IDLE on success and shows ERROR if the request failed. The
 * six-state preview is still available by tapping the orb or picking a chip: preview states are
 * labelled "PREVIEW" and make no network call. Starting a chat send leaves preview and shows the
 * real THINKING state. The speaking envelope remains synthetic until Phase 4 provides real audio.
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
    onOrbStateChanged: (BliziMode, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    // -1 means "not previewing": the orb follows the real chat state.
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

    val mode = when {
        chat.isSending -> BliziMode.THINKING
        previewMode != null -> previewMode
        chat.lastError != null -> BliziMode.ERROR
        else -> BliziMode.IDLE
    }
    val isPreview = previewMode != null && !chat.isSending

    // Synthetic 0..1 speech envelope for the speaking preview only. Stops with the lifecycle
    // (screen off / backgrounded), so nothing consumes CPU while the phone is idle.
    LaunchedEffect(mode, lifecycleOwner) {
        if (mode != BliziMode.SPEAKING) {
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

    // Stable lambda so the orb's smoothing effect is not restarted by recomposition.
    val audioLevel = remember { { previewLevel.floatValue } }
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
        if (!chat.isSending) {
            clearError()
            previewOrdinal = if (next == BliziMode.IDLE) NO_PREVIEW else next.ordinal
        }
    }

    val orbTap: () -> Unit = {
        if (!chat.isSending) {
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
        if (!chat.isSending && chat.input.isNotBlank() && setup.hasNvidiaKey) {
            // A real request takes over from any preview animation.
            previewOrdinal = NO_PREVIEW
            onSend()
        }
    }

    // A new conversation is allowed at any time; while a reply is pending it also cancels
    // the in-flight request in the view model, and the orb returns to live idle.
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
        onOrbTap = orbTap,
        onSelectMode = selectMode,
        onInputChange = onInputChange,
        onSend = sendMessage,
        onNewConversation = newConversation,
        onOpenSettings = onOpenSettings,
        onOpenLogs = onOpenLogs,
        modifier = modifier,
    )
}
