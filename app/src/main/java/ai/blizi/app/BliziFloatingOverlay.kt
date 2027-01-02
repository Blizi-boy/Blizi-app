package ai.blizi.app

import ai.blizi.core.common.BliziMode
import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.feature.orb.BliziOrbFace
import ai.blizi.feature.tools.Tool
import ai.blizi.feature.tools.ToolContext
import ai.blizi.feature.tools.ToolOutcome
import ai.blizi.feature.tools.ToolSpec
import ai.blizi.feature.tools.optionalString
import ai.blizi.feature.tools.phone.PhoneActionTool
import ai.blizi.feature.tools.phone.PhoneScreenshotTool
import ai.blizi.feature.tools.phone.PhoneScreenTool
import ai.blizi.feature.tools.control.PhoneUseSession
import ai.blizi.feature.voice.VoiceFeatures
import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt

/** Default caption shown before any phone tool has reported a more specific action. */
private const val DEFAULT_CAPTION = "Working on your phone…"
private const val MAX_CAPTION_CHARS = 60

/** Timing for the floating pill lifecycle. */
private const val SHOW_ANIM_MS = 180L
private const val HIDE_ANIM_MS = 160L
private const val IDLE_LINGER_MS = 900L
private const val ORB_SNAP_MS = 200L
private const val DOUBLE_TAP_MS = 300L
private const val PULSE_PERIOD_MS = 1500

/** Window placement and geometry. */
private const val EDGE_MARGIN_DP = 12f
private const val PILL_HEIGHT_DP = 72f
private const val ORB_SIZE_DP = 56f
private const val CAPTION_MAX_WIDTH_DP = 178f
private const val STOP_BUTTON_DP = 36f

private val PillShape = RoundedCornerShape(percent = 50)
private val PillHeight = PILL_HEIGHT_DP.dp
private val OrbSize = ORB_SIZE_DP.dp
private val CaptionMaxWidth = CAPTION_MAX_WIDTH_DP.dp
private val StopButtonSize = STOP_BUTTON_DP.dp
private val PillBackgroundTop = Color(0xF2151C27)
private val PillBackgroundBottom = Color(0xE6080D14)
private val PillBorderTop = Color.White.copy(alpha = 0.22f)
private val PillBorderBottom = Color.White.copy(alpha = 0.05f)
private val CaptionColor = Color(0xFFF1F6FC)
private val StopColor = Color(0xCCFF4444)

private val ZeroVoiceFeatures: () -> VoiceFeatures = { VoiceFeatures.ZERO }

/**
 * Floating "living body" orb shown over other apps while Blizi is operating the phone.
 *
 * The window is a `TYPE_ACCESSIBILITY_OVERLAY` attached to the currently connected
 * [AccessibilityService] (so no `SYSTEM_ALERT_WINDOW` permission is needed). It is driven
 * directly by [PhoneUseSession] flows ([session.busy], [session.overlayHidden],
 * [session.cursor]) — no polling loop. It hides immediately while screenshots are captured so
 * the orb never appears in a captured screen, and shows a distinct luminous Blizi orb with a
 * live caption and a working STOP button while Blizi works.
 */
class BliziFloatingOverlay(private val session: PhoneUseSession) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var service: AccessibilityService? = null
    private var windowManager: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var host: Host? = null
    private var activeTools = 0
    private var appearAnimator: ValueAnimator? = null
    private var dismissAnimator: ValueAnimator? = null
    private var observeJob: kotlinx.coroutines.Job? = null

    private val caption = MutableStateFlow(DEFAULT_CAPTION)

    private val hideRunnable = Runnable {
        if (!isWorking) hideAnimated()
    }

    /** True while phone work is happening (busy flow or an in-flight decorated tool call). */
    private val isWorking: Boolean
        get() = session.busy.value || activeTools > 0

    /**
     * Attaches the overlay to a connected accessibility service and starts observing
     * [session.busy] / [session.overlayHidden]. Idempotent.
     */
    fun attach(service: AccessibilityService) {
        mainHandler.post {
            if (this.service === service) {
                applyVisibility()
                return@post
            }
            stopObserving()
            hideImmediately()
            this.service = service
            windowManager = runCatching { service.getSystemService(WindowManager::class.java) }.getOrNull()
            params = null
            startObserving()
            applyVisibility()
        }
    }

    /**
     * Detaches the overlay from [service] (or whichever service is attached when null) and
     * removes the window synchronously so the dying service never leaks a window. Ignores a
     * mismatched service.
     */
    fun detach(service: AccessibilityService? = null) {
        mainHandler.post {
            if (service != null && this.service !== service) return@post
            stopObserving()
            hideImmediately()
            this.service = null
            windowManager = null
            params = null
        }
    }

    /** Brings [MainActivity] to the front from the accessibility service. */
    fun returnToBlizi(service: AccessibilityService) {
        runCatching {
            val intent = Intent(service, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }
            service.startActivity(intent)
        }
    }

    /** Brings [MainActivity] to the front using the currently attached service, if any. */
    fun returnToBlizi() {
        val svc = service ?: return
        returnToBlizi(svc)
    }

    private fun startObserving() {
        stopObserving()
        observeJob = scope.launch {
            combine(session.busy, session.overlayHidden) { busy, hidden -> busy to hidden }
                .collect { (busy, hidden) ->
                    sessionBusyAndHidden = busy to hidden
                    mainHandler.post { applyVisibility() }
                }
        }
    }

    private fun stopObserving() {
        observeJob?.cancel()
        observeJob = null
    }

    // cached latest (busy, hidden) so decorator-driven updates can re-apply visibility
    private var sessionBusyAndHidden: Pair<Boolean, Boolean> = Pair(false, false)

    private fun applyVisibility() {
        val (busy, hidden) = sessionBusyAndHidden
        val workActive = busy || activeTools > 0
        if (hidden) {
            mainHandler.removeCallbacks(hideRunnable)
            hideImmediately()
            return
        }
        if (workActive) {
            mainHandler.removeCallbacks(hideRunnable)
            ensureShown()
            return
        }
        scheduleHide()
    }

    /**
     * Called by the phone tool decorator just before a phone tool runs. Increments the active
     * tool count, updates the live caption, and shows the pill immediately.
     */
    fun onPhoneToolStarted(caption: String? = null) {
        mainHandler.post {
            activeTools += 1
            caption?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                this.caption.value = value.take(MAX_CAPTION_CHARS)
            }
            applyVisibility()
        }
    }

    /** Called by the phone tool decorator when a phone tool finishes (including cancellation). */
    fun onPhoneToolFinished() {
        mainHandler.post {
            activeTools = (activeTools - 1).coerceAtLeast(0)
            applyVisibility()
        }
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching(block)
        } else {
            mainHandler.post { runCatching(block) }
        }
    }

    private fun scheduleHide() {
        mainHandler.removeCallbacks(hideRunnable)
        if (host == null) {
            caption.value = DEFAULT_CAPTION
            return
        }
        mainHandler.postDelayed(hideRunnable, IDLE_LINGER_MS)
    }

    private fun hideAnimated() {
        val current = host ?: return
        if (isWorking) return
        val from = current.view.alpha
        if (from <= 0.01f) {
            removeHost()
            return
        }
        animateAlpha(current, from, 0f, HIDE_ANIM_MS, appearing = false)
    }

    private fun hideImmediately() {
        mainHandler.removeCallbacks(hideRunnable)
        removeHost()
    }

    private fun cancelAppear() {
        val animator = appearAnimator
        appearAnimator = null
        animator?.cancel()
    }

    private fun cancelDismiss() {
        val animator = dismissAnimator
        dismissAnimator = null
        animator?.cancel()
    }

    private fun animateAlpha(
        target: Host,
        from: Float,
        to: Float,
        durationMs: Long,
        appearing: Boolean,
    ) {
        if (appearing) {
            cancelAppear()
            cancelDismiss()
        } else {
            cancelDismiss()
        }
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                if (host === target) {
                    target.view.alpha = animation.animatedValue as Float
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (appearing) {
                        if (appearAnimator === animation) {
                            appearAnimator = null
                            if (host === target) target.view.alpha = 1f
                        }
                    } else if (dismissAnimator === animation) {
                        dismissAnimator = null
                        if (host === target && !isWorking) removeHost()
                    }
                }
            })
        }
        if (appearing) appearAnimator = animator else dismissAnimator = animator
        animator.start()
    }

    private fun removeHost() {
        mainHandler.removeCallbacks(hideRunnable)
        val current = host ?: return
        host = null
        params = null
        cancelAppear()
        cancelDismiss()
        val wm = windowManager
        if (wm != null) runCatching { wm.removeViewImmediate(current.view) }
        runCatching { current.destroy() }
        caption.value = DEFAULT_CAPTION
    }

    private fun ensureShown() {
        val svc = service ?: return
        val wm = windowManager
            ?: runCatching { svc.getSystemService(WindowManager::class.java) }.getOrNull()
                ?.also { windowManager = it }
            ?: return

        val existing = host
        if (existing != null) {
            cancelDismiss()
            if (existing.view.alpha < 1f) {
                animateAlpha(existing, existing.view.alpha, 1f, SHOW_ANIM_MS, appearing = true)
            }
            return
        }

        val layoutParams = params ?: createParams(svc).also { params = it }
        val created = Host(svc) {
            FloatingPill(session, onStop = ::requestStopUi, onReturnToBlizi = ::returnToBlizi, onDrag = ::dragOrb, onDragEnd = ::snapOrbToEdge)
        }

        created.view.alpha = 0f
        val added = runCatching { wm.addView(created.view, layoutParams) }.isSuccess
        if (!added) {
            runCatching { created.destroy() }
            return
        }
        host = created
        runCatching { created.resume() }
        animateAlpha(created, 0f, 1f, SHOW_ANIM_MS, appearing = true)
    }

    /** STOP was tapped: signal the session and pin the caption to "Stopping…". */
    private fun requestStopUi() {
        session.requestStop()
        caption.value = "Stopping…"
    }

    private fun dragOrb(dx: Float, dy: Float) {
        val current = host ?: return
        val wm = windowManager ?: return
        val lp = params ?: return
        val bounds = screenSize(wm)
        val density = current.view.resources.displayMetrics.density
        val edge = (EDGE_MARGIN_DP * density).roundToInt()
        val viewWidth = current.view.width.coerceAtLeast(0)
        val viewHeight = current.view.height.coerceAtLeast(0)
        val maxX = (bounds.x - viewWidth - edge).coerceAtLeast(edge)
        val maxY = (bounds.y - viewHeight - edge).coerceAtLeast(edge)
        // Gravity is TOP or START, so x is the inset from the start edge.
        lp.x = (lp.x + dx.roundToInt()).coerceIn(edge, maxX)
        lp.y = (lp.y + dy.roundToInt()).coerceIn(edge, maxY)
        runCatching { wm.updateViewLayout(current.view, lp) }
    }

    private fun snapOrbToEdge() {
        val current = host ?: return
        val wm = windowManager ?: return
        val lp = params ?: return
        val bounds = screenSize(wm)
        val density = current.view.resources.displayMetrics.density
        val edge = (EDGE_MARGIN_DP * density).roundToInt()
        val viewWidth = current.view.width.coerceAtLeast(0)
        val left = bounds.x - viewWidth - lp.x
        val centerX = left + viewWidth / 2f
        val targetX = if (centerX > bounds.x / 2f) {
            // Closer to the right edge: tuck against the right.
            bounds.x - viewWidth - edge
        } else {
            edge
        }
        val from = lp.x.toFloat()
        val anim = ValueAnimator.ofFloat(from, targetX.toFloat()).apply {
            duration = ORB_SNAP_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                lp.x = (a.animatedValue as Float).toInt()
                runCatching { wm.updateViewLayout(current.view, lp) }
            }
        }
        anim.start()
    }

    private fun createParams(context: Context): WindowManager.LayoutParams {
        val metrics = context.resources.displayMetrics
        val edge = (EDGE_MARGIN_DP * metrics.density).roundToInt()
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = edge
            y = statusBarHeight(context) + edge
        }
    }

    private fun statusBarHeight(context: Context): Int {
        val res = context.resources
        val fallback = (28f * res.displayMetrics.density).roundToInt()
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) {
            runCatching { res.getDimensionPixelSize(id) }.getOrDefault(fallback)
        } else {
            fallback
        }
    }

    private fun screenSize(wm: WindowManager): Point =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            Point().also { wm.defaultDisplay.getRealSize(it) }
        }

    /**
     * Compose host for the overlay window: supplies the view-tree lifecycle, view model store
     * and saved state owners that [ComposeView] needs outside an Activity, mirroring the
     * reference OverlayWindow pattern.
     */
    private class Host(
        context: Context,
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
}

// -------------------------------------------------------------------------------------------
// Compose pill UI: living Blizi orb + live caption + STOP button
// -------------------------------------------------------------------------------------------

@Composable
private fun FloatingPill(
    session: PhoneUseSession,
    onStop: () -> Unit,
    onReturnToBlizi: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val cursor by session.cursor.collectAsState()
    val decoratorCaption by pillCaption.collectAsState()
    var stopping by remember { mutableStateOf(false) }
    // A new tool/caption clears the manual "Stopping…" override.
    LaunchedEffect(Pair(cursor.caption, decoratorCaption)) {
        stopping = false
    }
    val liveCaption = if (cursor.caption.isNullOrBlank()) null else cursor.caption
    val displayCaption = if (stopping) "Stopping…" else
        liveCaption ?: decoratorCaption.takeIf { it.isNotBlank() } ?: DEFAULT_CAPTION

    val pulse by animateFloatAsState(
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = PULSE_PERIOD_MS),
            repeatMode = RepeatMode.Restart,
        ),
    )
    val ringTravel by animateFloatAsState(
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200),
            repeatMode = RepeatMode.Restart,
        ),
    )

    var lastTap by remember { mutableLongStateOf(0L) }

    Box(
        modifier = Modifier
            .height(PillHeight)
            .clip(PillShape)
            .background(
                Brush.horizontalGradient(colors = listOf(PillBackgroundTop, PillBackgroundBottom)),
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(colors = listOf(PillBorderTop, PillBorderBottom)),
                shape = PillShape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val touchSlop = viewConfiguration.touchSlop
                    var dragging = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (dragging) {
                                change.consume()
                                onDragEnd()
                            } else {
                                val now = System.currentTimeMillis()
                                if (now - lastTap < DOUBLE_TAP_MS && lastTap != 0L) {
                                    onReturnToBlizi()
                                }
                                lastTap = now
                                // Do not consume the tap: BliziOrbFace squints on tap.
                            }
                            break
                        }
                        if (!dragging) {
                            val totalX = change.position.x - down.position.x
                            val totalY = change.position.y - down.position.y
                            if (totalX * totalX + totalY * totalY > touchSlop * touchSlop) {
                                dragging = true
                                change.consume()
                            }
                        } else {
                            val delta = change.position - change.previousPosition
                            if (delta.x != 0f || delta.y != 0f) onDrag(delta.x, delta.y)
                            change.consume()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Animated sweeping outer energy ring + cyan/amber glow halo around the orb.
        Box(modifier = Modifier.size(OrbSize)) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = size.minDimension / 2f
                val ringStroke = 4f
                val ringBounds = ComposeRect(
                    Offset(ringStroke / 2f, ringStroke / 2f),
                    Size(size.width - ringStroke, size.height - ringStroke),
                )
                val sweep = Brush.sweepGradient(
                    colors = listOf(Color(0xFF00D4FF), Color(0xFFFF9900), Color(0xFF00D4FF)),
                    center = center,
                )
                drawArc(
                    brush = sweep,
                    startAngle = ringTravel * 360f,
                    sweepAngle = 80f,
                    useCenter = false,
                    topLeft = ringBounds.topLeft,
                    size = ringBounds.size,
                    style = Stroke(width = ringStroke),
                )
                drawCircle(color = Color(0xFF00D4FF).copy(alpha = 0.30f * pulse), center = center, radius = radius * 1.5f)
                drawCircle(color = Color(0xFFFF9900).copy(alpha = 0.20f * pulse), center = center, radius = radius * 2.05f)
            }
            BliziOrbFace(
                voiceFeatures = ZeroVoiceFeatures,
                mood = BliziMode.EXECUTING,
                size = OrbSize,
            )
        }
        BasicText(
            text = displayCaption,
            style = TextStyle(
                color = CaptionColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.1.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = CaptionMaxWidth)
                .padding(start = 8.dp, end = 8.dp),
        )
        StopButton(onStop = onStop)
    }
}

/** Compact red-tinted STOP button on the living orb pill. */
@Composable
private fun StopButton(onStop: () -> Unit) {
    Box(
        modifier = Modifier
            .size(StopButtonSize)
            .clip(CircleShape)
            .background(StopColor)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onStop() })
            },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = "✕",
            style = TextStyle(color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold),
        )
    }
}

/**
 * Private mutable holder for the decorator-driven caption so [FloatingPill] can read it as
 * Compose state without exposing it as a public API.
 */
private val pillCaption: MutableStateFlow<String> = MutableStateFlow(DEFAULT_CAPTION)

// -------------------------------------------------------------------------------------------
// Phone tool decorator: drives overlay visibility + live captions from real tool arguments
// -------------------------------------------------------------------------------------------

/**
 * Transparent wrapper around a phone [Tool]. Delegates every spec, permission, timeout and
 * execution detail to the real tool, and only reports start/finish so the overlay can show the
 * matching caption and hide again when no phone work is running.
 */
internal class OverlayPhoneTool(
    private val delegate: Tool,
    private val overlay: BliziFloatingOverlay,
) : Tool {
    override val spec: ToolSpec get() = delegate.spec
    override val endsTurn: Boolean get() = delegate.endsTurn
    override val defaultPermission: ToolPermission get() = delegate.defaultPermission
    override val timeoutMs: Long get() = delegate.timeoutMs
    override val runsAlongside: Boolean get() = delegate.runsAlongside

    override fun spec(settings: ToolSettings): ToolSpec = delegate.spec(settings)

    override fun promptNote(settings: ToolSettings): String? = delegate.promptNote(settings)

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome =
        tracked(arguments) { delegate.execute(arguments, settings) }

    override suspend fun execute(
        arguments: JsonObject,
        settings: ToolSettings,
        context: ToolContext,
    ): ToolOutcome = tracked(arguments) { delegate.execute(arguments, settings, context) }

    private suspend fun tracked(
        arguments: JsonObject,
        block: suspend () -> ToolOutcome,
    ): ToolOutcome {
        overlay.onPhoneToolStarted(captionForPhoneTool(delegate.spec.name, arguments))
        return try {
            block()
        } finally {
            overlay.onPhoneToolFinished()
        }
    }
}

private fun captionForPhoneTool(toolName: String, arguments: JsonObject): String = when (toolName) {
    PhoneActionTool.NAME -> captionForPhoneAction(arguments)
    PhoneScreenTool.NAME -> arguments.optionalString("say")?.let(::clipCaption) ?: "Reading the screen…"
    PhoneScreenshotTool.NAME -> arguments.optionalString("say")?.let(::clipCaption) ?: "Taking a screenshot…"
    else -> arguments.optionalString("say")?.let(::clipCaption) ?: DEFAULT_CAPTION
}

private fun captionForPhoneAction(arguments: JsonObject): String {
    val firstStep = (arguments["steps"] as? JsonArray)?.firstOrNull() as? JsonObject
    val step = if (arguments.optionalString("action") != null) arguments else firstStep ?: arguments
    step.optionalString("say")?.let { return clipCaption(it) }
    val app = step.optionalString("app")
    val key = step.optionalString("key")
    return when (step.optionalString("action")?.lowercase()) {
        "open_app" -> if (app != null) "Opening ${app.take(40)}…" else "Opening app…"
        "open_link" -> "Opening link…"
        "type" -> "Typing…"
        "tap", "tap_at" -> "Tapping…"
        "long_press" -> "Long-pressing…"
        "double_tap" -> "Double-tapping…"
        "scroll", "scroll_to" -> "Scrolling…"
        "swipe" -> "Swiping…"
        "drag" -> "Dragging…"
        "press" -> if (key != null) "Pressing ${key.replace('_', ' ')}…" else "Pressing a key…"
        "show_user" -> "Showing you…"
        "wait", "wait_for" -> "Waiting…"
        else -> DEFAULT_CAPTION
    }
}

private fun clipCaption(text: String): String = text.trim().take(MAX_CAPTION_CHARS)
