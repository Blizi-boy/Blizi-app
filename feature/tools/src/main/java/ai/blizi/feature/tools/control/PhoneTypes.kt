package ai.blizi.feature.tools.control

import android.graphics.Rect
import android.os.Bundle

/** A rectangle in screen coordinates. */
data class ScreenBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun isEmpty(): Boolean = width <= 0 || height <= 0

    fun clippedTo(screen: ScreenPoint): ScreenBox {
        val clipped = ScreenBox(
            left.coerceAtLeast(0),
            top.coerceAtLeast(0),
            right.coerceAtMost(screen.x),
            bottom.coerceAtMost(screen.y),
        )
        return if (clipped.isEmpty()) this else clipped
    }

    fun intersects(other: ScreenBox): Boolean {
        return left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }

    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom

    fun toRect(): Rect = Rect(left, top, right, bottom)
}

/** A point in screen coordinates. */
data class ScreenPoint(val x: Int, val y: Int)

/** A fingerprint + labels probe of a screen, used for change detection. */
data class ScreenProbe(
    val packageName: String?,
    val fingerprint: Long,
    val labels: List<String>,
    val loading: Boolean,
) {
    fun shows(text: String): Boolean = labels.any { it.contains(text, ignoreCase = true) }
}

/** A node in the accessibility window tree. */
data class UiNode(
    val packageName: String?,
    val className: String?,
    val viewId: String?,
    val label: String,
    val bounds: ScreenBox,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean?,
    val isFocused: Boolean,
    val isVisible: Boolean,
    val childCount: Int,
    val parent: UiNode?,
    val text: String?,
    /** Refresh this node from the live accessibility tree; true if the node may have changed. */
    val refresh: () -> Boolean = { false },
    /** Perform an accessibility action on this node. Returns true if the action was dispatched. */
    val perform: (actionId: Int, arguments: Bundle?) -> Boolean = { _, _ -> false },
    /** Focus this node if it's editable. */
    val inputFocus: () -> UiNode? = { null },
    /** Fetch child node at [index], or null if unavailable. */
    val child: (index: Int) -> UiNode? = { null },
)

/** A window in the accessibility tree. */
data class UiWindow(
    val kind: WindowKind,
    val isActive: Boolean,
    val isFocused: Boolean,
    val bounds: ScreenBox,
    private val loadRoot: () -> UiNode?,
) {
    val root: UiNode? by lazy(LazyThreadSafetyMode.NONE) { loadRoot() }
}

/** Kind of accessibility window. */
enum class WindowKind(val label: String) {
    APP("app"),
    KEYBOARD("keyboard"),
    SYSTEM("system"),
    OVERLAY("overlay"),
    OTHER("other"),
}

/** Global keys that can be pressed. */
enum class GlobalKey(
    val key: String,
    val code: Int,
) {
    BACK("back", android.view.KeyEvent.KEYCODE_BACK),
    HOME("home", android.view.KeyEvent.KEYCODE_HOME),
    RECENTS("recents", 177),
    NOTIFICATIONS("notifications", android.view.KeyEvent.KEYCODE_NOTIFICATION),
    QUICK_SETTINGS("quick_settings", -1),
    LOCK_SCREEN("lock_screen", -1),
    SCREENSHOT("screenshot", -1),
}

/** Result of grabbing the screen. */
sealed interface Grab {
    class Image(val bitmap: android.graphics.Bitmap) : Grab
    data class Error(val reason: String) : Grab
}

/** Abstract host providing access to the accessibility service and input injection. */
interface PhoneHost {
    val isOwnScreen: Boolean
    val size: ScreenPoint
    val cutouts: List<ScreenBox>
    val injector: InputInjector

    fun windows(): List<UiWindow>

    fun activeRoot(): UiNode?

    fun fullRoot(root: UiNode?): UiNode?

    fun forget()

    suspend fun <T> withQuietKeyboard(wasOpen: Boolean, block: suspend () -> T): T

    suspend fun tap(x: Int, y: Int): Boolean

    suspend fun longPress(x: Int, y: Int): Boolean

    suspend fun doubleTap(x: Int, y: Int): Boolean

    suspend fun swipe(from: ScreenPoint, to: ScreenPoint, durationMs: Long): Boolean

    suspend fun swipeAndHold(from: ScreenPoint, to: ScreenPoint, durationMs: Long): Boolean

    suspend fun drag(points: List<ScreenPoint>, durationMs: Long): Boolean

    suspend fun press(key: GlobalKey): String?

    suspend fun start(intent: android.content.Intent)

    suspend fun returnTo(packageName: String): Boolean

    suspend fun showUser(): String?

    suspend fun holderOf(packageName: String): AppHolder?

    suspend fun grab(): Grab
}

/** Who holds an app: the user or another agent. */
enum class AppHolder { USER, OTHER_AGENT }

/** Injects input events into the system. */
interface InputInjector {
    suspend fun tap(x: Int, y: Int): Boolean

    suspend fun longPress(x: Int, y: Int, durationMs: Long): Boolean

    suspend fun swipe(from: ScreenPoint, to: ScreenPoint, durationMs: Long): Boolean

    suspend fun enter(): Boolean
}

/** Direction of a swipe/scroll gesture. */
enum class SwipeDirection(
    val key: String,
    val revealed: String,
    val isDiagonal: Boolean,
) {
    UP("up", "content below", false),
    DOWN("down", "content above", false),
    LEFT("left", "content to the right", false),
    RIGHT("right", "content to the left", false),
    UP_LEFT("up_left", "content down-right", true),
    UP_RIGHT("up_right", "content down-left", true),
    DOWN_LEFT("down_left", "content up-right", true),
    DOWN_RIGHT("down_right", "content up-left", true);

    val opposite: SwipeDirection by lazy {
        when (this) {
            UP -> DOWN
            DOWN -> UP
            LEFT -> RIGHT
            RIGHT -> LEFT
            UP_LEFT -> DOWN_RIGHT
            UP_RIGHT -> DOWN_LEFT
            DOWN_LEFT -> UP_RIGHT
            DOWN_RIGHT -> UP_LEFT
        }
    }
}

/** A planned swipe gesture. */
data class SwipePlan(
    val finger: SwipeDirection,
    val from: ScreenPoint,
    val to: ScreenPoint,
    val durationMs: Long,
)

/** Plans a swipe inside a container. */
object SwipePlanner {
    const val CONTAINER_REACH = 0.8f

    fun inside(
        container: ScreenBox,
        direction: SwipeDirection,
        reach: Float = CONTAINER_REACH,
        durationMs: Long = 800,
    ): SwipePlan {
        val cx = container.centerX
        val cy = container.centerY
        val h = container.height * reach
        val w = container.width * reach
        val (from, to) = when (direction) {
            SwipeDirection.UP -> Pair(ScreenPoint(cx, (cy + h).toInt()), ScreenPoint(cx, (cy - h).toInt()))
            SwipeDirection.DOWN -> Pair(ScreenPoint(cx, (cy - h).toInt()), ScreenPoint(cx, (cy + h).toInt()))
            SwipeDirection.LEFT -> Pair(ScreenPoint((cx + w).toInt(), cy), ScreenPoint((cx - w).toInt(), cy))
            SwipeDirection.RIGHT -> Pair(ScreenPoint((cx - w).toInt(), cy), ScreenPoint((cx + w).toInt(), cy))
            else -> Pair(ScreenPoint(cx, cy), ScreenPoint(cx, cy))
        }
        return SwipePlan(direction, from, to, durationMs)
    }

    fun plan(spec: SwipeSpec, screenWidth: Int, screenHeight: Int): SwipePlan {
        val from = ScreenPoint(spec.fromX.coerceIn(0, screenWidth - 1), spec.fromY.coerceIn(0, screenHeight - 1))
        val to = ScreenPoint(spec.toX.coerceIn(0, screenWidth - 1), spec.toY.coerceIn(0, screenHeight - 1))
        val finger = when {
            kotlin.math.abs(spec.toY - spec.fromY) > kotlin.math.abs(spec.toX - spec.fromX) -> {
                if (spec.toY < spec.fromY) SwipeDirection.UP else SwipeDirection.DOWN
            }
            spec.toX < spec.fromX -> SwipeDirection.LEFT
            else -> SwipeDirection.RIGHT
        }
        return SwipePlan(finger, from, to, spec.durationMs)
    }
}

/** A swipe specification from a tool call. */
data class SwipeSpec(
    val fromX: Int,
    val fromY: Int,
    val toX: Int,
    val toY: Int,
    val durationMs: Long = 800,
) {
    data class Point(val x: Int, val y: Int)
}
