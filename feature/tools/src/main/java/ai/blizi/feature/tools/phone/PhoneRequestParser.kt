package ai.blizi.feature.tools.phone

import ai.blizi.feature.tools.ToolArgumentException
import ai.blizi.feature.tools.control.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull

/** Parses JSON arguments into a [PhoneRequest] for phone_action. */
object PhoneRequestParser {
    const val MAX_STEPS = 10
    const val ACTIONS = "tap, long_press, double_tap, tap_at, type, scroll, scroll_to, swipe, drag, press, open_app, open_link, show_user, wait, wait_for"

    /** Common parameter names models use instead of `text` for the type action. */
    private val TEXT_ALIASES = listOf("value", "message", "input", "query")

    fun parse(arguments: JsonObject): PhoneRequest {
        val steps = mutableListOf<PhoneStep>()
        val singleAction = optString(arguments, "action")
        val singleSay = optString(arguments, "say")

        if (singleAction != null) {
            val step = parseStep(singleAction, arguments, singleSay)
            steps += step
        } else {
            val stepsArray = optArray(arguments, "steps")
            for (i in stepsArray.indices) {
                val stepObj = stepsArray[i] as? JsonObject ?: continue
                val actionName = optString(stepObj, "action") ?: continue
                val say = optString(stepObj, "say")
                steps += parseStep(actionName, stepObj, say)
            }
        }

        val observe = when (val obs = optString(arguments, "observe")) {
            "screenshot" -> Observe.SCREENSHOT
            "changes" -> Observe.CHANGES
            "none" -> Observe.NONE
            else -> Observe.SCREEN
        }
        val stopOnError = optString(arguments, "on_error") != "continue"

        return PhoneRequest(steps, observe, stopOnError)
    }

    private fun parseStep(actionName: String, args: JsonObject, say: String?): PhoneStep {
        val action = when (actionName.lowercase()) {
            "tap" -> PhoneActionTap(targetOrNull(args))
            "long_press" -> PhoneActionLongPress(targetOrNull(args))
            "double_tap" -> PhoneActionDoubleTap(targetOrNull(args))
            "tap_at" -> PhoneActionTapAt(
                x = requireInt(args, "x"),
                y = requireInt(args, "y"),
            )
            "type" -> PhoneActionType(
                text = typedText(args),
                target = typeTargetOrNull(args),
                submit = optBoolean(args, "submit") ?: false,
            )
            "scroll" -> PhoneActionScroll(
                direction = directionOrNull(args) ?: SwipeDirection.DOWN,
                target = targetOrNull(args),
            )
            "scroll_to" -> PhoneActionScrollTo(
                selector = selectorOrNull(args) ?: ElementSelector(null, null, null, false, null),
                direction = directionOrNull(args) ?: SwipeDirection.DOWN,
                maxSwipes = optInt(args, "max_swipes") ?: 10,
            )
            "swipe" -> PhoneActionSwipe(
                spec = swipeSpecOrNull(args) ?: SwipeSpec(0, 0, 0, 0),
            )
            "drag" -> PhoneActionDrag(
                path = dragPathOrNull(args),
                durationMs = optInt(args, "duration_ms")?.toLong(),
            )
            "press" -> PhoneActionPress(
                key = globalKeyOrNull(args),
            )
            "open_app" -> PhoneActionOpenApp(
                name = requireString(args, "app"),
            )
            "open_link" -> PhoneActionOpenLink(
                url = requireString(args, "url"),
            )
            "show_user" -> PhoneActionShowUser
            "wait" -> PhoneActionWait(
                millis = optInt(args, "ms")?.toLong() ?: 1000L,
            )
            "wait_for" -> PhoneActionWaitFor(
                condition = waitConditionOrNull(args),
                timeoutMs = optInt(args, "timeout_ms")?.toLong() ?: 10_000L,
            )
            else -> throw ToolArgumentException("Unknown action: $actionName. Available: $ACTIONS")
        }
        return PhoneStep(action, say)
    }

    // ---- JsonObject helper methods (regular methods) ----

    private fun optString(obj: JsonObject, name: String): String? =
        (obj[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun optInt(obj: JsonObject, name: String): Int? = (obj[name] as? JsonPrimitive)?.intOrNull

    private fun optBoolean(obj: JsonObject, name: String): Boolean? = (obj[name] as? JsonPrimitive)?.booleanOrNull

    private fun optArray(obj: JsonObject, name: String): JsonArray = obj[name] as? JsonArray ?: JsonArray(emptyList())

    private fun requireInt(obj: JsonObject, name: String): Int =
        optInt(obj, name) ?: throw ToolArgumentException("A non-empty integer parameter '$name' is required")

    private fun requireString(obj: JsonObject, name: String): String =
        optString(obj, name) ?: throw ToolArgumentException("A non-empty string parameter '$name' is required")

    private fun targetOrNull(args: JsonObject): ai.blizi.feature.tools.control.Target? {
        val element = optInt(args, "element")
        if (element != null) return ai.blizi.feature.tools.control.Target.Numbered(element)
        val selector = selectorOrNull(args)
        if (selector != null) return ai.blizi.feature.tools.control.Target.Selected(selector)
        return null
    }

    /** For type, `text` is the content to enter, never a selector; only element/id/role target the field. */
    private fun typeTargetOrNull(args: JsonObject): ai.blizi.feature.tools.control.Target? {
        val element = optInt(args, "element")
        if (element != null) return ai.blizi.feature.tools.control.Target.Numbered(element)
        val selector = selectorOrNull(args, includeText = false)
        if (selector != null) return ai.blizi.feature.tools.control.Target.Selected(selector)
        return null
    }

    private fun typedText(args: JsonObject): String {
        val value = optString(args, "text")
            ?: TEXT_ALIASES.firstNotNullOfOrNull { optString(args, it) }
        return value ?: throw ToolArgumentException(
            "type needs \"text\" (the characters to type), e.g. " +
                "{\"action\":\"type\",\"element\":5,\"text\":\"hello\",\"submit\":true}",
        )
    }

    private fun selectorOrNull(args: JsonObject, includeText: Boolean = true): ElementSelector? {
        val text = if (includeText) optString(args, "text") else null
        val id = optString(args, "id")
        val role = optString(args, "role")
        if (text == null && id == null && role == null) return null
        return ElementSelector(
            text = text,
            id = id,
            role = role,
            exact = optBoolean(args, "exact") ?: false,
            index = optInt(args, "index"),
        )
    }

    private fun directionOrNull(args: JsonObject): SwipeDirection? {
        val dir = optString(args, "direction")
        return when (dir?.lowercase()) {
            "up" -> SwipeDirection.UP
            "down" -> SwipeDirection.DOWN
            "left" -> SwipeDirection.LEFT
            "right" -> SwipeDirection.RIGHT
            else -> null
        }
    }

    private fun swipeSpecOrNull(args: JsonObject): SwipeSpec? {
        val fromX = optInt(args, "from_x") ?: optInt(args, "x") ?: 0
        val fromY = optInt(args, "from_y") ?: optInt(args, "y") ?: 0
        val toX = optInt(args, "to_x") ?: 0
        val toY = optInt(args, "to_y") ?: 0
        val durationMs = optInt(args, "duration_ms")?.toLong() ?: 800
        return SwipeSpec(fromX, fromY, toX, toY, durationMs)
    }

    private fun dragPathOrNull(args: JsonObject): List<SwipeSpec.Point> {
        val pathArray = optArray(args, "path")
        return pathArray.mapNotNull { point ->
            val pointObj = point as? JsonObject ?: return@mapNotNull null
            val x = optInt(pointObj, "x") ?: 0
            val y = optInt(pointObj, "y") ?: 0
            SwipeSpec.Point(x, y)
        }
    }

    private fun globalKeyOrNull(args: JsonObject): GlobalKey {
        val key = optString(args, "key") ?: "back"
        return when (key.lowercase()) {
            "back" -> GlobalKey.BACK
            "home" -> GlobalKey.HOME
            "recents" -> GlobalKey.RECENTS
            "notifications" -> GlobalKey.NOTIFICATIONS
            "quick_settings" -> GlobalKey.QUICK_SETTINGS
            "lock_screen" -> GlobalKey.LOCK_SCREEN
            "screenshot" -> GlobalKey.SCREENSHOT
            else -> GlobalKey.BACK
        }
    }

    private fun waitConditionOrNull(args: JsonObject): WaitCondition {
        val type = optString(args, "type") ?: "text_visible"
        return when (type.lowercase()) {
            "text_visible" -> WaitCondition.TextVisible(requireString(args, "text"))
            "text_gone" -> WaitCondition.TextGone(requireString(args, "text"))
            "app" -> WaitCondition.AppInFront(requireString(args, "package"))
            "idle" -> WaitCondition.Idle(optInt(args, "quiet_ms")?.toLong() ?: 400L)
            "screen_changed" -> WaitCondition.ScreenChanged
            else -> WaitCondition.TextVisible(requireString(args, "text"))
        }
    }
}
