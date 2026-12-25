package ai.blizi.feature.orb

import ai.blizi.core.common.OrbDynamics
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Animation clock for the orb. It advances in ~30 fps steps only while the activity is RESUMED
 * (screen on and Blizi in front) and stays frozen in between, so nothing animates on a dark
 * screen or in the background. Resuming continues from the frozen time with no jump.
 */
@Composable
fun rememberOrbTime(): State<Long> {
    val time = remember { mutableLongStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var elapsed = time.longValue
            var last = SystemClock.elapsedRealtimeNanos()
            while (isActive) {
                delay(OrbDynamics.FRAME_INTERVAL_MS)
                val now = SystemClock.elapsedRealtimeNanos()
                val delta = (now - last).coerceIn(0L, MAX_FRAME_GAP_NANOS)
                last = now
                elapsed += delta
                time.longValue = elapsed
            }
        }
    }
    return time
}

private const val MAX_FRAME_GAP_NANOS = 100_000_000L
