package ai.blizi.feature.tools.control

/** The action the LLM wants the phone to perform. */
sealed interface PhoneAction {
    val title: String
    fun touchesScreen(): Boolean = false
    fun usesNumbers(): Boolean = false
    fun usesCoordinates(): Boolean = false
    fun mayChangeScreen(): Boolean = false
    fun pressesInPlace(): Boolean = false
    fun opensScreen(): Boolean = false
    fun dependOnLook(): Boolean = false
}

/** Tap a numbered element or a target found by text/id/role. */
data class PhoneActionTap(
    val target: Target? = null,
) : PhoneAction {
    override val title: String = "tap"
    override fun touchesScreen(): Boolean = true
    override fun usesNumbers(): Boolean = target is Target.Numbered
}

/** Long-press an element. */
data class PhoneActionLongPress(
    val target: Target? = null,
) : PhoneAction {
    override val title: String = "long press"
    override fun touchesScreen(): Boolean = true
    override fun usesNumbers(): Boolean = target is Target.Numbered
}

/** Double-tap an element. */
data class PhoneActionDoubleTap(
    val target: Target? = null,
) : PhoneAction {
    override val title: String = "double tap"
    override fun touchesScreen(): Boolean = true
    override fun usesNumbers(): Boolean = target is Target.Numbered
}

/** Tap at absolute screen coordinates. */
data class PhoneActionTapAt(
    val x: Int,
    val y: Int,
) : PhoneAction {
    override val title: String = "tap at $x,$y"
    override fun touchesScreen(): Boolean = true
    override fun usesCoordinates(): Boolean = true
}

/** Type text into a field. */
data class PhoneActionType(
    val text: String,
    val target: Target? = null,
    val submit: Boolean = false,
) : PhoneAction {
    override val title: String = "type"
    override fun touchesScreen(): Boolean = true
    override fun usesNumbers(): Boolean = target is Target.Numbered
}

/** Scroll a scrollable area in a direction. */
data class PhoneActionScroll(
    val direction: SwipeDirection,
    val target: Target? = null,
) : PhoneAction {
    override val title: String = "scroll ${direction.key}"
    override fun touchesScreen(): Boolean = true
    override fun mayChangeScreen(): Boolean = true
}

/** Scroll until an element matching the selector is visible. */
data class PhoneActionScrollTo(
    val selector: ElementSelector,
    val direction: SwipeDirection? = null,
    val maxSwipes: Int = 10,
) : PhoneAction {
    override val title: String = "scroll to ${selector.describe()}"
    override fun touchesScreen(): Boolean = true
    override fun mayChangeScreen(): Boolean = true
}

/** Swipe from one point to another (a gesture, not a list scroll). */
data class PhoneActionSwipe(
    val spec: SwipeSpec,
) : PhoneAction {
    override val title: String = "swipe ${spec.fromX},${spec.fromY} to ${spec.toX},${spec.toY}"
    override fun touchesScreen(): Boolean = true
    override fun usesCoordinates(): Boolean = true
    override fun mayChangeScreen(): Boolean = true
}

/** Drag through multiple points. */
data class PhoneActionDrag(
    val path: List<SwipeSpec.Point>,
    val durationMs: Long? = null,
) : PhoneAction {
    override val title: String = "drag ${path.size} points"
    override fun touchesScreen(): Boolean = true
    override fun usesCoordinates(): Boolean = true
    override fun mayChangeScreen(): Boolean = true
}

/** Press a global key (back, home, etc.). */
data class PhoneActionPress(
    val key: GlobalKey,
) : PhoneAction {
    override val title: String = "press ${key.key}"
    override fun pressesInPlace(): Boolean = true
}

/** Open an installed app by name. */
data class PhoneActionOpenApp(
    val name: String,
) : PhoneAction {
    override val title: String = "open app $name"
    override fun opensScreen(): Boolean = true
    override fun mayChangeScreen(): Boolean = true
}

/** Open a URL, deep link, or settings page. */
data class PhoneActionOpenLink(
    val url: String,
) : PhoneAction {
    override val title: String = "open link $url"
    override fun opensScreen(): Boolean = true
    override fun mayChangeScreen(): Boolean = true
}

/** Show the user's screen (move background app to front). */
object PhoneActionShowUser : PhoneAction {
    override val title: String = "show user screen"
    override fun mayChangeScreen(): Boolean = true
}

/** Wait for a number of milliseconds. */
data class PhoneActionWait(
    val millis: Long,
) : PhoneAction {
    override val title: String = "wait ${millis}ms"
}

/** Wait until a condition is met on screen. */
data class PhoneActionWaitFor(
    val condition: WaitCondition,
    val timeoutMs: Long = 10_000,
) : PhoneAction {
    override val title: String = "wait for ${condition}"
    override fun mayChangeScreen(): Boolean = true
}

/** A target element, either by number or by selector. */
sealed interface Target {
    data class Numbered(val number: Int) : Target
    data class Selected(val selector: ElementSelector) : Target
}

/** A step in a multi-step phone action request. */
data class PhoneStep(
    val action: PhoneAction,
    val say: String? = null,
)

/** A request with one or more steps. */
data class PhoneRequest(
    val steps: List<PhoneStep>,
    val observe: Observe = Observe.SCREEN,
    val stopOnError: Boolean = true,
)

/** What to observe after executing a request. */
enum class Observe {
    SCREEN, CHANGES, SCREENSHOT, NONE
}

/** Result of executing a single step. */
sealed interface ActionResult {
    data class Done(val note: String) : ActionResult
    data class Failed(val reason: String) : ActionResult
}

/** A step report with title and result. */
data class StepReport(
    val title: String,
    val result: ActionResult,
)

/** The full report of executing a phone request. */
data class PhoneReport(
    val steps: List<StepReport>,
    val screenChanged: Boolean,
    val observed: String?,
    val hint: String?,
    val observe: Observe,
    val sparseScreen: Boolean,
    val notice: String?,
) {
    val failed: Boolean get() = steps.any { it.result is ActionResult.Failed }

    fun render(): String {
        val lines = mutableListOf<String>()
        steps.forEach { step ->
            when (step.result) {
                is ActionResult.Done -> lines.add("✓ ${step.title}: ${step.result.note}")
                is ActionResult.Failed -> lines.add("✗ ${step.title}: ${step.result.reason}")
            }
        }
        if (screenChanged) lines.add("Screen changed.")
        observed?.takeIf { it.isNotBlank() }?.let {
            lines.add("")
            lines.add(it)
        }
        notice?.let { lines.add("") ; lines.add(it) }
        return lines.joinToString("\n")
    }
}
