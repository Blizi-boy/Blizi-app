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

/**
 * Phase 2 host for [BliziInterfaceScreen]. It supplies the preview state machine and the
 * synthetic speech envelope used while previewing the speaking animation. In later phases
 * the real brain/voice pipeline will provide the mode and the live audio level instead.
 */
@Composable
fun BliziHomeRoute(
    setup: InterfaceSetup,
    addressName: String,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    onPreviewModeChanged: (BliziMode) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedMode by rememberSaveable { mutableStateOf(BliziMode.IDLE) }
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

    // Synthetic 0..1 speech envelope for the speaking preview only. Stops with the lifecycle
    // (screen off / backgrounded), so nothing consumes CPU while the phone is idle.
    LaunchedEffect(selectedMode, lifecycleOwner) {
        if (selectedMode != BliziMode.SPEAKING) {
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

    val selectMode: (BliziMode) -> Unit = { next ->
        if (next != selectedMode) {
            selectedMode = next
            onPreviewModeChanged(next)
        }
    }

    BliziInterfaceScreen(
        mode = selectedMode,
        timeState = timeState,
        audioLevel = audioLevel,
        setup = setup,
        addressName = addressName,
        hourOfDay = hourOfDay,
        onOrbTap = { selectMode(selectedMode.next()) },
        onSelectMode = selectMode,
        onOpenSettings = onOpenSettings,
        onOpenLogs = onOpenLogs,
        modifier = modifier,
    )
}
