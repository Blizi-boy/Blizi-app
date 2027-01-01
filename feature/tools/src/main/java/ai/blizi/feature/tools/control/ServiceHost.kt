package ai.blizi.feature.tools.control

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A PhoneHost backed by an AccessibilityService. */
class ServiceHost(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
) : PhoneHost {
    override val isOwnScreen: Boolean get() = true

    override val size: ScreenPoint
        get() {
            val display = service.context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            val point = android.graphics.Point()
            display.defaultDisplay.getRealSize(point)
            return ScreenPoint(point.x, point.y)
        }

    override val cutouts: List<ScreenBox> get() = emptyList()

    override val injector: InputInjector get() = AccessibilityInjector(service)

    override fun windows(): List<UiWindow> {
        val windows = mutableListOf<UiWindow>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            for (i in 0 until service.windows.size) {
                val awInfo = service.windows[i]
                val kind = when (awInfo.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> WindowKind.APP
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowKind.KEYBOARD
                    AccessibilityWindowInfo.TYPE_SYSTEM -> WindowKind.SYSTEM
                    AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WindowKind.OVERLAY
                    else -> WindowKind.OTHER
                }
                windows += UiWindow(
                    kind = kind,
                    isActive = awInfo.isActive,
                    isFocused = awInfo.isFocused,
                    bounds = ScreenBox(
                        awInfo.frameInsets.left,
                        awInfo.frameInsets.top,
                        awInfo.frameInsets.right,
                        awInfo.frameInsets.bottom,
                    ),
                    loadRoot = {
                        val node = awInfo.root
                        if (node == null) null else fromAccessibilityNodeInfo(node)
                    },
                )
            }
        }
        return windows
    }

    override fun activeRoot(): UiNode? {
        val root = service.rootInActiveWindow
        return if (root == null) null else fromAccessibilityNodeInfo(root)
    }

    override fun fullRoot(root: UiNode?): UiNode? = root

    override fun forget() {
        // No caching in this implementation
    }

    override suspend fun <T> withQuietKeyboard(wasOpen: Boolean, block: suspend () -> T): T = block()

    override suspend fun tap(x: Int, y: Int): Boolean = injector.tap(x, y)

    override suspend fun longPress(x: Int, y: Int): Boolean = injector.longPress(x, y, PhoneGestures.LONG_PRESS_MS)

    override suspend fun doubleTap(x: Int, y: Int): Boolean = injector.tap(x, y) && injector.tap(x, y)

    override suspend fun swipe(from: ScreenPoint, to: ScreenPoint, durationMs: Long): Boolean =
        injector.swipe(from, to, durationMs)

    override suspend fun swipeAndHold(from: ScreenPoint, to: ScreenPoint, durationMs: Long): Boolean =
        injector.swipe(from, to, durationMs)

    override suspend fun drag(points: List<ScreenPoint>, durationMs: Long): Boolean {
        if (points.isEmpty()) return false
        var result = true
        var current = points[0]
        for (i in 1 until points.size) {
            val next = points[i]
            result = result && injector.swipe(current, next, durationMs / points.size)
            current = next
        }
        return result
    }

    override suspend fun press(key: GlobalKey): String? {
        withContext(Dispatchers.Main) {
            service.performGlobalAction(key.code)
        }
        return null
    }

    override suspend fun start(intent: Intent) {
        withContext(Dispatchers.Main) {
            service.context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override suspend fun returnTo(packageName: String): Boolean {
        return false
    }

    override suspend fun showUser(): String? = null

    override suspend fun holderOf(packageName: String): AppHolder? = null

    override suspend fun grab(): Grab {
        return withContext(Dispatchers.Default) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val result = service.screenshot()
                if (result != null) {
                    Grab.Image(result)
                } else {
                    Grab.Error("Screenshot returned null")
                }
            } else {
                Grab.Error("Screenshot requires Android 10+ (API 29)")
            }
        }
    }

    /** Injects input via AccessibilityService.dispatchGesture. */
    private class AccessibilityInjector(private val service: AccessibilityService) : InputInjector {
        override suspend fun tap(x: Int, y: Int): Boolean = withContext(Dispatchers.Main) {
            PhoneGestures.tap(service, x, y)
        }

        override suspend fun longPress(x: Int, y: Int, durationMs: Long): Boolean = withContext(Dispatchers.Main) {
            PhoneGestures.longPress(service, x, y, durationMs)
        }

        override suspend fun swipe(from: ScreenPoint, to: ScreenPoint, durationMs: Long): Boolean =
            withContext(Dispatchers.Main) {
                PhoneGestures.swipe(service, from.x, from.y, to.x, to.y, durationMs)
            }

        override suspend fun enter(): Boolean = withContext(Dispatchers.Main) {
            PhoneGestures.enter(service)
        }
    }

    /** Converts an AccessibilityNodeInfo to a Blizi UiNode. */
    fun fromAccessibilityNodeInfo(info: AccessibilityNodeInfo): UiNode {
        val label = buildString {
            val text = info.text ?: ""
            val contentDesc = info.contentDescription ?: ""
            val combined = if (text.isNotEmpty()) text else contentDesc
            if (combined.isNotEmpty()) {
                append(combined.take(120))
            }
        }
        val bounds = android.graphics.Rect()
        info.getBoundsInScreen(bounds)
        val clickable = info.isClickable || info.isLongClickable
        val editable = info.isEditable
        val scrollable = info.isScrollable
        val checkable = info.isCheckable
        return UiNode(
            packageName = info.packageName,
            className = info.className,
            viewId = info.viewIdResourceName,
            label = label,
            bounds = ScreenBox(bounds.left, bounds.top, bounds.right, bounds.bottom),
            isClickable = clickable,
            isLongClickable = clickable,
            isEditable = editable,
            isScrollable = scrollable,
            isCheckable = checkable,
            isChecked = if (checkable) info.isChecked else null,
            isFocused = info.isFocused,
            isVisible = info.isVisibleToUser,
            childCount = info.childCount,
            parent = null,
            text = info.text,
            refresh = { info.refresh() },
            perform = { actionId, arguments ->
                if (arguments != null) {
                    info.performAction(actionId, arguments)
                } else {
                    info.performAction(actionId)
                }
            },
            inputFocus = {
                if (editable && info.isFocusable) info else null
            },
        )
    }
}
