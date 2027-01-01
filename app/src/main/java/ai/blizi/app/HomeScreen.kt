package ai.blizi.app

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.brain.BliziBrain
import ai.blizi.feature.orb.BliziHomeRoute
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.orb.InterfaceSetup
import ai.blizi.feature.voice.FishSpeechClient
import ai.blizi.feature.voice.SpeechInput
import ai.blizi.feature.voice.VoiceSpeaker
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.launch

/**
 * Home destination: connects the Room-backed settings state and the Phase 4 conversation/voice
 * view model to the photo-orb interface. Only key presence flags and the non-secret form of
 * address cross into the interface module; the NVIDIA and Fish Audio keys themselves are read
 * by the view model at send/speak time and never enter UI state.
 *
 * Microphone permission is requested only when the user taps MIC. If it is refused, the view
 * model reports that plainly in the thread and the orb shows ERROR — nothing pretends to listen.
 */
@Composable
fun HomeRoute(
    repository: SettingsRepository,
    brain: BliziBrain,
    toolRegistry: ToolRegistry,
    fishSpeech: FishSpeechClient,
    speechInput: SpeechInput,
    speaker: VoiceSpeaker,
    log: BliziLog,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val context = LocalContext.current
    val chatViewModel: HomeChatViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                HomeChatViewModel(
                    repository = repository,
                    brain = brain,
                    log = log,
                    speechInput = speechInput,
                    fishSpeech = fishSpeech,
                    speaker = speaker,
                    toolRegistry = toolRegistry,
                )
            }
        },
    )
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            chatViewModel.toggleListening()
        } else {
            chatViewModel.onMicPermissionDenied()
        }
    }
    val onMicTap: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            chatViewModel.toggleListening()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Voice only runs while the Home screen is started: leaving for Settings or the background
    // cancels listening/speech, and returning re-enables speech for new replies.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { chatViewModel.onAppForegrounded() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { chatViewModel.onAppBackgrounded() }

    val status by repository.keyStatus.collectAsStateWithLifecycle()
    val addressName by repository.addressName.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val setup = InterfaceSetup(
        hasNvidiaKey = status.hasNvidiaKey,
        hasFishKey = status.hasFishKey,
        hasVoiceId = status.hasVoiceId,
    )
    BliziHomeRoute(
        setup = setup,
        addressName = addressName,
        chat = chatViewModel.uiState,
        onInputChange = chatViewModel::onInputChange,
        onSend = chatViewModel::send,
        onNewConversation = chatViewModel::newConversation,
        onClearError = chatViewModel::dismissError,
        onOpenSettings = onOpenSettings,
        onOpenLogs = onOpenLogs,
        voiceLevel = chatViewModel::currentAudioLevel,
        voiceFeatures = { chatViewModel.uiState.voiceFeatures() },
        onMicTap = onMicTap,
        // Answer the pending tool-approval dialog and complete the suspended onToolApproval call.
        onToolDecision = { allowed, forSession ->
            chatViewModel.respondToToolApproval(allowed, forSession)
        },
        onOrbStateChanged = { mode, isPreview ->
            scope.launch {
                log.info(
                    "Interface",
                    if (isPreview) "Preview state -> ${mode.name}" else "Live state -> ${mode.name}",
                )
            }
        },
    )
}
