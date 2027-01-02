package ai.blizi.feature.tools.control

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** A PhoneHost backed by an AccessibilityService. */
class ServiceHost(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
) : PhoneHost {
    override val isOwnScreen: Boolean get() = true

    override val size: ScreenPoint
        get() {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            val point = android.graphics.Point()
            if (wm != null) {
                val display = wm.defaultDisplay
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.JELLY_BEAN_MR1) {
                    display.getRealSize(point)
                } else {
                    display.getSize(point)
                }
            }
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
                // Use default bounds since frame may not be available at all API levels
                val bounds = ScreenBox(0, 0, size.x, size.y)
                windows += UiWindow(
                    kind = kind,
                    isActive = awInfo.isActive,
                    isFocused = awInfo.isFocused,
                    bounds = bounds,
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

    override suspend fun doubleTap(x: Int, y: Int): Boolean {
        if (!injector.tap(x, y)) return false
        kotlinx.coroutines.delay(70L)
        return injector.tap(x, y)
    }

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
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override suspend fun returnTo(packageName: String): Boolean {
        return false
    }

    override suspend fun showUser(): String? = null

    override suspend fun holderOf(packageName: String): AppHolder? = null

    override suspend fun grab(): Grab {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Grab.Error("Phone screenshots require Android 11 or later.")
        }
        return suspendCancellableCoroutine { continuation ->
            service.takeScreenshot(
                0,
                service.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        var bitmap: Bitmap? = null
                        try {
                            bitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            val image = bitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            if (continuation.isActive) {
                                continuation.resume(
                                    image?.let(Grab::Image) ?: Grab.Error("Android could not decode the phone screenshot."),
                                )
                            } else {
                                image?.recycle()
                            }
                        } catch (_: RuntimeException) {
                            if (continuation.isActive) {
                                continuation.resume(Grab.Error("Android could not decode the phone screenshot."))
                            }
                        } finally {
                            bitmap?.recycle()
                            buffer.close()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (continuation.isActive) {
                            continuation.resume(Grab.Error("Android could not capture the phone screen (error $errorCode)."))
                        }
                    }
                },
            )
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
    fun fromAccessibilityNodeInfo(
        info: AccessibilityNodeInfo,
        parentNode: UiNode? = null,
    ): UiNode {
        val label = buildString {
            val text = info.text ?: ""
            val contentDesc = info.contentDescription ?: ""
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) info.hintText ?: "" else ""
            val combined = when {
                text.isNotEmpty() -> text
                contentDesc.isNotEmpty() -> contentDesc
                else -> hint
            }
            if (combined.isNotEmpty()) {
                append(combined.take(120))
            }
        }
        val bounds = android.graphics.Rect()
        info.getBoundsInScreen(bounds)
        val clickable = info.isClickable
        val longClickable = info.isLongClickable
        val editable = info.isEditable
        val scrollable = info.isScrollable
        val checkable = info.isCheckable
        lateinit var node: UiNode
        node = UiNode(
            packageName = info.packageName?.toString(),
            className = info.className?.toString(),
            viewId = info.viewIdResourceName?.toString(),
            label = label.toString(),
            bounds = ScreenBox(bounds.left, bounds.top, bounds.right, bounds.bottom),
            isClickable = clickable,
            isLongClickable = longClickable,
            isEditable = editable,
            isScrollable = scrollable,
            isCheckable = checkable,
            isChecked = if (checkable) info.isChecked else null,
            isFocused = info.isFocused,
            isVisible = info.isVisibleToUser,
            childCount = info.childCount,
            parent = parentNode,
            text = info.text?.toString(),
            refresh = { runCatching { info.refresh() }.getOrDefault(false) },
            perform = { actionId: Int, arguments: Bundle? ->
                runCatching {
                    if (arguments != null) info.performAction(actionId, arguments)
                    else info.performAction(actionId)
                }.getOrDefault(false)
            },
            inputFocus = {
                val focused = runCatching { info.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                when {
                    focused != null -> fromAccessibilityNodeInfo(focused)
                    editable && info.isFocusable -> node
                    else -> null
                }
            },
            child = { index ->
                runCatching { info.getChild(index) }.getOrNull()?.let { childInfo ->
                    fromAccessibilityNodeInfo(childInfo, parentNode = node)
                }
            },
        )
        return node
    }
}
