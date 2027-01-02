package ai.blizi.app

import ai.blizi.feature.tools.control.PhoneUseSession
import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.roundToInt

private const val GLOW_STROKE = 14f
private const val GLOW_CORNER = 28f
private const val GLOW_FADE_MS = 350
private const val CURSOR_SIZE = 26f
private const val RIPPLE_MS = 500
private const val TRAIL_STROKE = 6f
private const val SNAP_EDGE_MARGIN = 16f
private const val TRAVEL_MS = 4000

/**
 * Full-screen, non-touchable edge-glow + live cursor overlay shown over other apps while Blizi
 * operates the phone.
 *
 * The window is a `TYPE_ACCESSIBILITY_OVERLAY` attached to the [AccessibilityService] (no
 * `SYSTEM_ALERT_WINDOW` permission needed). It draws a breathing cyan/amber edge border while
 * Blizi is busy, a gliding cursor with tap ripples and haptics, a drag trail, and a dark-glass
 * caption chip. Everything is hidden immediately when [PhoneUseSession.overlayHidden] is true so
 * screenshots never capture the overlay.
 */
class BliziScreenEffectsOverlay(private val session: PhoneUseSession) {
    private val scopeJob = SupervisorJob()
    private val scope = CoroutineScope(scopeJob + Dispatchers.Main.immediate)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var service: AccessibilityService? = null
    private var windowManager: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var host: Host? = null
    private var observeJob: kotlinx.coroutines.Job? = null

    private val hideRunnable = Runnable {
        host?.view?.visibility = View.INVISIBLE
    }

    /** Attaches the effects overlay to a connected accessibility service. Idempotent. */
    fun attach(service: AccessibilityService) {
        mainHandler.post {
            if (this.service === service) {
                applyVisibility(session.busy.value, session.overlayHidden.value)
                return@post
            }
            stopObserving()
            removeHost()
            this.service = service
            windowManager = runCatching { service.getSystemService(WindowManager::class.java) }.getOrNull()
            params = null
            startObserving()
            applyVisibility(session.busy.value, session.overlayHidden.value)
        }
    }

    /** Detaches the overlay and removes its window. Ignores mismatched services. */
    fun detach(service: AccessibilityService? = null) {
        mainHandler.post {
            if (service != null && this.service !== service) return@post
            stopObserving()
            removeHost()
            this.service = null
            windowManager = null
            params = null
        }
    }

    fun onDestroy() {
        detach(null)
        scopeJob.cancel()
    }

    private fun startObserving() {
        stopObserving()
        observeJob = scope.launch {
            combine(session.busy, session.overlayHidden) { busy, hidden -> busy to hidden }
                .collect { (busy, hidden) ->
                    applyVisibility(busy, hidden)
                }
        }
    }

    private fun stopObserving() {
        observeJob?.cancel()
        observeJob = null
    }

    private fun applyVisibility(busy: Boolean, hidden: Boolean) {
        val current = host
        if (hidden) {
            mainHandler.removeCallbacks(hideRunnable)
            current?.view?.visibility = View.INVISIBLE
            return
        }
        if (busy) {
            ensureShown()
            mainHandler.removeCallbacks(hideRunnable)
            current?.view?.visibility = View.VISIBLE
            return
        }
        // Idle: let Compose fade the glow out, then hide the view.
        mainHandler.removeCallbacks(hideRunnable)
        mainHandler.postDelayed(hideRunnable, GLOW_FADE_MS.toLong())
    }

    private fun ensureShown() {
        val svc = service ?: return
        val wm = windowManager
            ?: runCatching { svc.getSystemService(WindowManager::class.java) }.getOrNull()
                ?.also { windowManager = it }
            ?: return

        val existing = host
        if (existing != null) return

        val layoutParams = params ?: createParams(svc).also { params = it }
        val created = Host(svc) {
            EffectsContent(session)
        }
        created.view.alpha = 0f
        val added = runCatching { wm.addView(created.view, layoutParams) }.isSuccess
        if (!added) {
            runCatching { created.destroy() }
            return
        }
        host = created
        runCatching { created.resume() }
    }

    private fun removeHost() {
        mainHandler.removeCallbacks(hideRunnable)
        val current = host ?: return
        host = null
        params = null
        val wm = windowManager
        if (wm != null) runCatching { wm.removeViewImmediate(current.view) }
        runCatching { current.destroy() }
    }

    private fun createParams(context: android.content.Context): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
    }

    /**
     * Compose host for the overlay window: supplies the view-tree lifecycle, view model store
     * and saved state owners that [ComposeView] needs outside an Activity.
     */
    private class Host(
        context: android.content.Context,
        content: @Composable () -> Unit,
    ) : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedState = SavedStateRegistryController.create(this)
        private var destroyed = false

        override val lifecycle: Lifecycle get() = registry
        override val viewModelStore = ViewModelStore()
        override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@Host)
            setViewTreeViewModelStoreOwner(this@Host)
            setViewTreeSavedStateRegistryOwner(this@Host)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent(content)
        }

        init {
            savedState.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun resume() {
            if (destroyed) return
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun destroy() {
            if (destroyed) return
            destroyed = true
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            runCatching { viewModelStore.clear() }
        }
    }

    @Composable
    private fun EffectsContent(session: PhoneUseSession) {
        val busy = session.busy.collectAsState().value
        val hidden = session.overlayHidden.collectAsState().value
        val cursor = session.cursor.collectAsState().value
        val show = busy && !hidden
        val glowAlpha by animateFloatAsState(
            targetValue = if (show) 1f else 0f,
            animationSpec = tween(GLOW_FADE_MS),
        )
        val travel by animateFloatAsState(
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(TRAVEL_MS), repeatMode = RepeatMode.Restart),
        )
        val cx by animateFloatAsState(
            targetValue = cursor.x,
            animationSpec = spring(dampingRatio = 0.22f, stiffness = 700f),
        )
        val cy by animateFloatAsState(
            targetValue = cursor.y,
            animationSpec = spring(dampingRatio = 0.22f, stiffness = 700f),
        )

        // Expanding tap ripple + haptic tick on every pressToken increment.
        val ripple = remember { Animatable(0f) }
        val view = LocalView.current
        LaunchedEffect(cursor.pressToken) {
            if (cursor.pressed) {
                ripple.snapTo(0f)
                ripple.animateTo(1f, tween(RIPPLE_MS))
                runCatching { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    .onFailure {
                        runCatching { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                    }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (!show) return@Canvas
                val size = this.size
                drawEdgeGlow(size, glowAlpha, travel)
                if (cursor.visible) {
                    val center = Offset(cx, cy)
                    if (cursor.dragging) {
                        drawTrail(center, Offset(cursor.targetX, cursor.targetY), glowAlpha)
                    }
                    drawRipple(center, ripple.value, CURSOR_SIZE)
                    drawCursor(center, if (cursor.pressed) 1f else 0f, CURSOR_SIZE)
                }
            }
        }
    }

    private fun DrawScope.drawEdgeGlow(size: androidx.compose.ui.geometry.Size, level: Float, travel: Float) {
        val stroke = GLOW_STROKE
        val inset = stroke / 2f
        val rect = androidx.compose.ui.geometry.Rect(
            Offset(inset, inset),
            Size(size.width - stroke, size.height - stroke),
        )
        val corner = CornerRadius(GLOW_CORNER)
        val colors = listOf(Color(0xFF00D4FF), Color(0xFFFFB300), Color(0xFFFF9900), Color(0xFF00D4FF))
        val ring = Brush.sweepGradient(colors = colors, center = center)

        // Breathing outer glow layers around all 4 edges.
        repeat(3) { i ->
            val w = stroke * (1.4f + i * 0.9f)
            val alpha = 0.22f * level * (1f - i * 0.26f)
            drawRoundRect(
                brush = ring,
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = corner,
                style = Stroke(width = w),
                alpha = alpha,
            )
        }
        // Inner crisp edge line wrapping all 4 edges.
        drawRoundRect(
            brush = ring,
            topLeft = rect.topLeft,
            size = rect.size,
            cornerRadius = corner,
            style = Stroke(width = 2f),
            alpha = 0.85f * level,
        )
        // Traveling highlight segment around the perimeter.
        drawTravelingHighlight(size, travel, level)
    }

    private fun DrawScope.drawTravelingHighlight(
        size: androidx.compose.ui.geometry.Size,
        travel: Float,
        level: Float,
    ) {
        val stroke = 8f
        val inset = stroke / 2f
        val w = size.width
        val h = size.height
        val seg = (w - stroke).coerceAtLeast(0f)
        val perimeter = 2 * seg + 2 * (h - stroke).coerceAtLeast(0f)
        if (perimeter <= 0f) return
        val d = (travel * perimeter) % perimeter
        val color = Color.White.copy(alpha = 0.8f * level)
        if (d < seg) {
            val x = inset + d
            drawLine(color, Offset(x, inset), Offset(x, inset + stroke), strokeWidth = stroke)
        } else if (d < seg * 2) {
            val y = inset + (d - seg)
            drawLine(color, Offset(w - inset - stroke, y), Offset(w - inset, y), strokeWidth = stroke)
        } else if (d < seg * 3) {
            val x = w - inset - stroke - (d - seg * 2)
            drawLine(color, Offset(x, h - inset - stroke), Offset(x, h - inset), strokeWidth = stroke)
        } else {
            val y = h - inset - stroke - (d - seg * 3)
            drawLine(color, Offset(inset, y), Offset(inset + stroke, y), strokeWidth = stroke)
        }
    }

    private fun DrawScope.drawCursor(center: Offset, pressed: Float, size: Float) {
        val color = Color(0xFF00D4FF)
        val r = size / 2f
        drawCircle(color = color.copy(alpha = 0.30f), center = center, radius = r * 2.4f)
        drawCircle(color = color.copy(alpha = 0.92f), center = center, radius = r * 1.25f, style = Stroke(width = 2.5f))
        drawCircle(color = Color.White.copy(alpha = 0.95f), center = center, radius = r * (0.62f + 0.30f * pressed))
    }

    private fun DrawScope.drawRipple(center: Offset, progress: Float, baseSize: Float) {
        if (progress <= 0f) return
        val color = Color(0xFF00D4FF)
        repeat(3) { i ->
            val p = progress - i * 0.28f
            if (p > 0f) {
                val r = baseSize * 1.3f * p
                val alpha = 0.55f * (1f - p)
                drawCircle(color = color.copy(alpha = alpha), center = center, radius = r, style = Stroke(width = 3.5f * (1f - p)))
            }
        }
    }

    private fun DrawScope.drawTrail(from: Offset, to: Offset, level: Float) {
        val color = Color(0xFFFF9900)
        repeat(3) { i ->
            val w = TRAIL_STROKE * (1f + i * 0.6f)
            val alpha = 0.75f * level * (1f - i * 0.25f)
            drawLine(color.copy(alpha = alpha), from, to, strokeWidth = w)
        }
        drawCircle(color = color.copy(alpha = 0.9f), center = from, radius = 5f)
        drawCircle(color = color.copy(alpha = 0.9f), center = to, radius = 5f)
    }
}
