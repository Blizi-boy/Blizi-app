package ai.blizi.app

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.brain.BliziBrain
import ai.blizi.feature.brain.NvidiaApi
import ai.blizi.feature.orb.BliziHomeRoute
import ai.blizi.feature.orb.InterfaceSetup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.launch

/**
 * Home destination: connects the Room-backed settings state and the Phase 3 chat view model
 * to the photo-orb interface. Only key presence flags and the non-secret form of address cross
 * into the interface module; the NVIDIA key itself is read by the view model at send time and
 * never enters UI state.
 */
@Composable
fun HomeRoute(
    repository: SettingsRepository,
    nvidiaApi: NvidiaApi,
    log: BliziLog,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val chatViewModel: HomeChatViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                HomeChatViewModel(
                    repository = repository,
                    brain = BliziBrain(nvidiaApi),
                    log = log,
                )
            }
        },
    )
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
