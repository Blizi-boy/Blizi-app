package ai.blizi.app

import ai.blizi.core.common.BliziMode
import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.orb.BliziHomeRoute
import ai.blizi.feature.orb.InterfaceSetup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/**
 * Home destination: connects the Room-backed settings state to the Phase 2 photo interface.
 * Only key presence flags and the non-secret form of address cross into the interface module;
 * the secrets themselves are never read here.
 */
@Composable
fun HomeRoute(
    repository: SettingsRepository,
    log: BliziLog,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
) {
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
        onOpenSettings = onOpenSettings,
        onOpenLogs = onOpenLogs,
        onPreviewModeChanged = { mode: BliziMode ->
            scope.launch { log.info("Interface", "Preview state -> ${mode.name}") }
        },
    )
}
