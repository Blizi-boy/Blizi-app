package ai.blizi.feature.tools.control

import android.content.Context
import android.content.Intent
import android.net.Uri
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
            sparseScreen = snapshot?.isSparse == false,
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
            is PhoneActionTapAt -> tapPoint(host, action.x, action.y, say)
            is PhoneActionType -> type(host, action, say)
            is PhoneActionScroll -> scroll(host, action.direction, say)
            is PhoneActionPress -> press(host, action.key, say)
            is PhoneActionOpenApp -> openApp(host, action.name, say)
            is PhoneActionWait -> pause(action.millis, say)
            else -> ActionResult.Failed("Action not implemented: ${action.title}")
        }
    }

    private suspend fun tap(host: PhoneHost, target: Target?, say: String?): ActionResult {
        val located = locate(host, target) ?: return ActionResult.Failed("No target specified")
        if (located !is Located.Ready) return ActionResult.Failed((located as Located.Problem).message)
        val x = located.box.centerX
        val y = located.box.centerY
        val caption = say ?: "tap [${located.element.number}]"
        val result = session.click(x, y, caption) {
            if (pressElement(host, located)) ActionResult.Done("Tapped [${located.element.number}]")
            else ActionResult.Failed("Tap did not go through")
        }
        return result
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
            return node.perform(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        return host.injector.tap(x, y)
    }

    private suspend fun type(host: PhoneHost, action: PhoneActionType, say: String?): ActionResult {
        val field = action.target?.let { target ->
            val located = locate(host, target)
            if (located !is Located.Ready) return ActionResult.Failed((located as Located.Problem).message)
            located
        }
        val editable = field?.node ?: reader.frontRoot(host)?.inputFocus()
            ?: return ActionResult.Failed("No input field is focused")
        if (!editable.isEditable) return ActionResult.Failed("Not a text field")
        val reads = editable.text.orEmpty()
        editable.perform(AccessibilityNodeInfo.ACTION_SET_TEXT, action.text)
        delay(100)
        editable.refresh()
        val now = editable.text.orEmpty()
        val typed = if (now == action.text) "Typed the text" else "Typed: ${now.take(60)}"
        return ActionResult.Done(typed)
    }

    private suspend fun scroll(host: PhoneHost, direction: SwipeDirection, say: String?): ActionResult {
        val screen = reader.screenSize(host)
        val plan = SwipePlanner.inside(ScreenBox(0, 0, screen.x, screen.y), direction.opposite)
        return session.dragging(plan.from.x, plan.from.y, plan.to.x, plan.to.y, plan.durationMs, say ?: "scroll") {
            host.swipeAndHold(plan.from, plan.to, plan.durationMs)
        }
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
            ?: return ActionResult.Failed("No app matches '$name'")
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            host.start(intent)
        } catch (e: Exception) {
            return ActionResult.Failed("Could not open ${app.label}: ${e.message}")
        }
        delay(2000)
        return ActionResult.Done("Opened ${app.label}")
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
                    is Pick.Ambiguous -> Located.Problem("Ambiguous: ${target.selector.describe()}")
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
