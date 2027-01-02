package ai.blizi.feature.tools.control

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Reading result from the screen. */
data class ScreenReading(
    val snapshot: ScreenSnapshot,
    val text: String,
    val isBlank: Boolean = false,
)

/** Result of locating a target element on screen. */
internal sealed interface Located {
    class Ready(val element: ScreenElement, val node: UiNode?, val box: ScreenBox) : Located
    class Problem(val message: String) : Located
}

/** Executes phone actions on a host: tap, type, scroll, swipe, press, open_app, wait. */
class PhoneExecutor(
    private val context: Context,
    private val session: PhoneUseSession,
    private val reader: ScreenReader,
) {
    internal val waiter = Waiter({ host: PhoneHost -> reader.probe(host) }, { System.currentTimeMillis() })

    suspend fun run(host: PhoneHost, request: PhoneRequest, guard: ActionGuard?): PhoneReport {
        session.clearStop()
        session.setAgentBusy(true)
        try {
            return runSteps(host, request, guard)
        } finally {
            session.setAgentBusy(false)
        }
    }

    private suspend fun runSteps(host: PhoneHost, request: PhoneRequest, guard: ActionGuard?): PhoneReport {
        val reports = mutableListOf<StepReport>()
        for (step in request.steps) {
            if (session.stopRequested.value) break
            val result = perform(host, step.action, step.say)
            reports += StepReport(step.action.title, result)
            if (result is ActionResult.Failed && request.stopOnError) break
        }
        val snapshot = if (request.observe == Observe.NONE) null else reader.snapshot(host)
        snapshot?.let { reader.markShown(it, session.chatId.value) }
        return PhoneReport(
            steps = reports,
            screenChanged = true,
            observed = snapshot?.describe(),
            hint = null,
            observe = request.observe,
            sparseScreen = snapshot?.isSparse == true,
            notice = null,
        )
    }

    suspend fun read(host: PhoneHost, detailed: Boolean, find: ElementSelector?): ScreenReading {
        val snapshot = reader.snapshot(host)
        reader.markShown(snapshot, session.chatId.value)
        val text = snapshot.describe(detailed, find)
        return ScreenReading(snapshot, text)
    }

    suspend fun page(host: PhoneHost): String {
        val snapshot = reader.snapshot(host)
        return snapshot.elements.joinToString("\n") { "[${it.number}] ${it.role}: ${it.label}" }
    }

    private suspend fun perform(host: PhoneHost, action: PhoneAction, say: String?): ActionResult {
        return when (action) {
            is PhoneActionTap -> tap(host, action.target, say)
            is PhoneActionLongPress -> longPress(host, action.target, say)
            is PhoneActionDoubleTap -> doubleTap(host, action.target, say)
            is PhoneActionTapAt -> tapPoint(host, action.x, action.y, say)
            is PhoneActionType -> type(host, action, say)
            is PhoneActionScroll -> scroll(host, action.direction, say)
            is PhoneActionSwipe -> swipe(host, action.spec)
            is PhoneActionPress -> press(host, action.key, say)
            is PhoneActionOpenApp -> openApp(host, action.name, say)
            is PhoneActionOpenLink -> openLink(host, action.url)
            is PhoneActionWait -> pause(action.millis, say)
            else -> ActionResult.Failed("Action not implemented: ${action.title}")
        }
    }

    private suspend fun tap(host: PhoneHost, target: Target?, say: String?): ActionResult {
        val located = locate(host, target) ?: return ActionResult.Failed("No target specified")
        if (located !is Located.Ready) return ActionResult.Failed((located as Located.Problem).message)
        val x = located.box.centerX
        val y = located.box.centerY
        val label = located.element.label.takeIf { it.isNotBlank() }?.take(32) ?: "[${located.element.number}]"
        val caption = say ?: "Tap $label"
        return session.click(x, y, caption) {
            if (pressElement(host, located)) ActionResult.Done("Tapped [${located.element.number}]")
            else ActionResult.Failed("Tap did not go through")
        }
    }

    private suspend fun longPress(host: PhoneHost, target: Target?, say: String?): ActionResult {
        val located = locate(host, target) ?: return ActionResult.Failed("No target specified")
        if (located !is Located.Ready) return ActionResult.Failed((located as Located.Problem).message)
        val x = located.box.centerX
        val y = located.box.centerY
        val label = located.element.label.takeIf { it.isNotBlank() }?.take(32) ?: "[${located.element.number}]"
        val caption = say ?: "Long-press $label"
        return session.click(x, y, caption) {
            if (host.longPress(x, y)) ActionResult.Done("Long-pressed [${located.element.number}]")
            else ActionResult.Failed("Long press cancelled")
        }
    }

    private suspend fun doubleTap(host: PhoneHost, target: Target?, say: String?): ActionResult {
        val located = locate(host, target) ?: return ActionResult.Failed("No target specified")
        if (located !is Located.Ready) return ActionResult.Failed((located as Located.Problem).message)
        val x = located.box.centerX
        val y = located.box.centerY
        val label = located.element.label.takeIf { it.isNotBlank() }?.take(32) ?: "[${located.element.number}]"
        val caption = say ?: "Double-tap $label"
        return session.doubleClick(x, y, caption) {
            if (host.doubleTap(x, y)) ActionResult.Done("Double-tapped [${located.element.number}]")
            else ActionResult.Failed("Double tap cancelled")
        }
    }

    private suspend fun swipe(host: PhoneHost, spec: SwipeSpec): ActionResult {
        val dx = Math.abs(spec.toX - spec.fromX)
        val dy = Math.abs(spec.toY - spec.fromY)
        val direction = when {
            dy > dx -> if (spec.toY > spec.fromY) "down" else "up"
            else -> if (spec.toX > spec.fromX) "right" else "left"
        }
        val caption = "Swipe $direction"
        val ok = session.dragging(spec.fromX, spec.fromY, spec.toX, spec.toY, spec.durationMs, caption) {
            if (host.swipe(ScreenPoint(spec.fromX, spec.fromY), ScreenPoint(spec.toX, spec.toY), spec.durationMs))
                ActionResult.Done("Swiped")
            else ActionResult.Failed("Swipe cancelled")
        }
        return if (ok) ActionResult.Done("Swiped") else ActionResult.Failed("Swipe cancelled")
    }

    private suspend fun openLink(host: PhoneHost, url: String): ActionResult {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            host.start(intent)
            delay(1500)
            ActionResult.Done("Opened link $url")
        } catch (e: Exception) {
            val reason = e.message?.trim()?.take(200)?.takeIf { it.isNotEmpty() } ?: e.javaClass.simpleName
            ActionResult.Failed("Could not open link: $reason")
        }
    }

    private suspend fun tapPoint(host: PhoneHost, x: Int, y: Int, say: String?): ActionResult =
        session.click(x, y, say ?: "tap at $x,$y") {
            if (host.tap(x, y)) ActionResult.Done("Tapped at $x,$y") else ActionResult.Failed("Tap cancelled")
        }

    private suspend fun pressElement(host: PhoneHost, target: Located.Ready): Boolean {
        val x = target.box.centerX
        val y = target.box.centerY
        if (host.tap(x, y)) return true
        val node = target.node
        if (node != null) {
            return node.perform(AccessibilityNodeInfo.ACTION_CLICK, null) == true
        }
        return host.injector.tap(x, y)
    }

    private suspend fun type(host: PhoneHost, action: PhoneActionType, say: String?): ActionResult {
        session.say("Typing \"${action.text.take(24)}\"")
        val field = action.target?.let { target ->
            val located = locate(host, target)
            if (located !is Located.Ready) return ActionResult.Failed((located as Located.Problem).message)
            located
        }
        val editable = field?.node ?: focusedInput(host)
            ?: return ActionResult.Failed("No input field is focused. Tap the input field first, or pass element=<number>.")
        if (!editable.isEditable) return ActionResult.Failed("Not a text field")
        // Focus the field first, then set its text via Accessibility ACTION_SET_TEXT.
        editable.perform(AccessibilityNodeInfo.ACTION_FOCUS, null)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
        }
        val setOk = editable.perform(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
        if (!setOk) {
            return ActionResult.Failed("Could not type text into that field")
        }
        if (action.submit && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            editable.perform(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id, null)
        }
        return ActionResult.Done("Typed: ${action.text.take(60)}")
    }

    /** The focused input, or the only editable field on screen when the model typed without tapping one. */
    private fun focusedInput(host: PhoneHost): UiNode? {
        val focused = reader.frontRoot(host)?.inputFocus()
        if (focused != null && focused.isEditable) return focused
        val snapshot = reader.snapshot(host)
        return snapshot.nodes.values
            .filter { it.isEditable && it.isVisible && !it.bounds.isEmpty() }
            .singleOrNull()
    }

    private suspend fun scroll(host: PhoneHost, direction: SwipeDirection, say: String?): ActionResult {
        val screen = reader.screenSize(host)
        val plan = SwipePlanner.inside(ScreenBox(0, 0, screen.x, screen.y), direction.opposite)
        val result = session.dragging(plan.from.x, plan.from.y, plan.to.x, plan.to.y, plan.durationMs, say ?: "scroll") {
            if (host.swipeAndHold(plan.from, plan.to, plan.durationMs)) ActionResult.Done("Scrolled") else ActionResult.Failed("Scroll cancelled")
        }
        return if (result) ActionResult.Done("Scrolled") else ActionResult.Failed("Scroll cancelled")
    }

    private suspend fun press(host: PhoneHost, key: GlobalKey, say: String?): ActionResult {
        withContext(Dispatchers.Main) {
            host.press(key)
        }
        return ActionResult.Done("Pressed ${key.key}")
    }

    private suspend fun openApp(host: PhoneHost, name: String, say: String?): ActionResult {
        val apps = InstalledApps.list(context.packageManager)
        val app = InstalledApps.best(apps, name)
            ?: return ActionResult.Failed(missingAppNote(apps, name))
        val intent = launchIntent(app)
            ?: return ActionResult.Failed(
                "Could not open ${app.label} (${app.packageName}): its launcher activity is unavailable (it may be disabled or uninstalled)",
            )
        val match = matchNote(apps, name, app)
        session.say("Opening $name…")
        try {
            host.start(intent)
        } catch (e: Exception) {
            val reason = e.message?.trim()?.take(200)?.takeIf { it.isNotEmpty() } ?: e.javaClass.simpleName
            return ActionResult.Failed("Could not open ${app.label}: $reason")
        }
        delay(2000)
        return ActionResult.Done("Opened ${app.label}$match")
    }

    private fun launchIntent(app: LaunchableApp): Intent? {
        val packageManager = context.packageManager
        val explicit = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (packageManager.resolveActivity(explicit, 0) != null) return explicit
        val fallback = packageManager.getLaunchIntentForPackage(app.packageName) ?: return null
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return fallback.takeIf { packageManager.resolveActivity(it, 0) != null }
    }

    private fun missingAppNote(apps: List<LaunchableApp>, name: String): String {
        if (apps.isEmpty()) return "No installed app matches \"$name\". No launchable apps were found on this phone."
        return "No installed app matches \"$name\". Installed apps: ${InstalledApps.names(apps)}"
    }

    private fun matchNote(apps: List<LaunchableApp>, name: String, app: LaunchableApp): String {
        if (InstalledApps.isExact(app, name)) return ""
        val others = InstalledApps.alternatives(apps, name, app)
        val also = if (others.isEmpty()) "" else ", other matches: ${others.joinToString { it.label }}"
        return " (closest match for \"$name\"$also)"
    }

    private suspend fun pause(millis: Long, say: String?): ActionResult {
        delay(millis)
        return ActionResult.Done("Waited ${millis}ms")
    }

    private suspend fun locate(host: PhoneHost, target: Target?): Located? {
        if (target == null) return null
        return when (target) {
            is Target.Numbered -> {
                val snapshot = reader.shown
                val element = snapshot?.elements?.getOrNull(target.number - 1)
                if (snapshot == null) Located.Problem("Read the screen first")
                else if (element == null) Located.Problem("No element [${target.number}]")
                else {
                    val node = snapshot.nodes[element.number]
                    Located.Ready(element, node, element.bounds)
                }
            }
            is Target.Selected -> {
                val snapshot = reader.snapshot(host)
                when (val pick = ElementPicker.pick(target.selector, snapshot.elements)) {
                    is Pick.Found -> {
                        val node = snapshot.nodes[pick.element.number]
                        Located.Ready(pick.element, node, pick.element.bounds)
                    }
                    is Pick.Ambiguous -> Located.Problem(
                        buildString {
                            append("Ambiguous: ${target.selector.describe()} matched ${pick.candidates.size} elements: ")
                            append(
                                pick.candidates.take(6).joinToString("; ") {
                                    "[${it.number}] ${it.role} \"${it.label.take(40)}\""
                                },
                            )
                            append(". Retry with element=<number> to pick one.")
                        },
                    )
                    is Pick.Missing -> Located.Problem("Not found: ${target.selector.describe()}")
                }
            }
        }
    }
}

/** Detects repeated loops. */
class RepeatGuard {
    private val history = mutableMapOf<String, Pair<Int, Boolean>>()
    fun record(actions: String, changed: Boolean): Boolean {
        val prev = history[actions]
        val count = (prev?.first ?: 0) + 1
        history[actions] = count to changed
        return count >= 2 && !changed
    }
}
