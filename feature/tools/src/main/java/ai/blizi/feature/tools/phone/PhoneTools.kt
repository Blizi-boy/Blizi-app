package ai.blizi.feature.tools.phone

import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.feature.tools.AttachmentStore
import ai.blizi.feature.tools.ContextualTool
import ai.blizi.feature.tools.ToolArgumentException
import ai.blizi.feature.tools.ToolContext
import ai.blizi.feature.tools.ToolOutcome
import ai.blizi.feature.tools.ToolSpec
import ai.blizi.feature.tools.optionalBoolean
import ai.blizi.feature.tools.optionalInt
import ai.blizi.feature.tools.optionalString
import ai.blizi.feature.tools.control.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Reads the phone screen as a numbered list of elements. */
class PhoneScreenTool(
    private val control: PhoneControl,
    private val attachments: AttachmentStore,
) : ContextualTool {
    override val spec: ToolSpec = ToolSpec(
        name = NAME,
        description = "Reads what is on the phone screen right now as a numbered list of elements with their role, text, state and center coordinates. " +
            "Call it when you need element numbers, text or the state of the screen.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                put("detailed", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Also list each element's exact bounds, view class and resource id")
                })
                put("whole_page", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Return the plain text of the whole page instead of the element list")
                })
                put("find", buildJsonObject {
                    put("type", "object")
                    put("description", "List only elements that match {text, id, role}")
                    putJsonObject("properties") {
                        put("text", buildJsonObject { put("type", "string"); put("description", "Visible text or content description") })
                        put("id", buildJsonObject { put("type", "string"); put("description", "View id without package") })
                        put("role", buildJsonObject { put("type", "string"); put("description", "Role: Button, Input, Switch, Checkbox, List, Image, Item, Text") })
                    }
                })
                put("say", buildJsonObject {
                    put("type", "string")
                    put("description", "Short caption shown next to the cursor")
                    put("maxLength", 60)
                })
            }
        },
    )

    override val defaultPermission: ToolPermission = ToolPermission.AUTO

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val desk = control.mainDesk(context.chatId ?: "")
        val findObj = arguments["find"] as? JsonObject
        val findSelector = findObj?.let {
            ElementSelector(
                text = it.optionalString("text"),
                id = it.optionalString("id"),
                role = it.optionalString("role"),
                exact = it.optionalBoolean("exact") ?: false,
                index = it.optionalInt("index"),
            )
        }
        val reading = desk.read(arguments.optionalString("say"), arguments.optionalBoolean("detailed") ?: false, findSelector)
            ?: return ToolOutcome.error(PhoneControl.NOT_CONNECTED)
        return if (reading.snapshot.needsRetry && findObj == null && !reading.isBlank) {
            desk.withPicture(reading.text, attachments)
        } else {
            ToolOutcome(reading.text)
        }
    }

    private suspend fun PhoneDesk.withPicture(text: String, attachments: AttachmentStore): ToolOutcome {
        val result = control.session.withOverlayHidden { screenshot(ScreenRegion.Full, marks = true) }
        return when (result) {
            is ScreenshotResult.Failed -> ToolOutcome("$text\n\nNo screenshot: ${result.reason}")
            is ScreenshotResult.Captured -> {
                val file = attachments.importBytes("screenshot.jpg", result.jpeg, forModel = true)
                ToolOutcome("$text\n\nScreenshot captured.", attachments = listOf(file))
            }
        }
    }

    companion object {
        const val NAME = "phone_screen"
    }
}

/** Takes a screenshot of the phone screen. */
class PhoneScreenshotTool(
    private val control: PhoneControl,
    private val attachments: AttachmentStore,
) : ContextualTool {
    override val spec: ToolSpec = ToolSpec(
        name = NAME,
        description = "Takes a picture of the phone screen so you can see it, not only read its text. " +
            "Without parameters it captures the whole screen. Pass element, x, y, width, height to capture only part.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                put("element", buildJsonObject {
                    put("type", "integer")
                    put("description", "Capture only this element of the latest phone_screen result")
                    put("minimum", 1)
                    put("maximum", 500)
                })
                put("x", buildJsonObject {
                    put("type", "integer")
                    put("description", "Left edge of the area in screen pixels")
                    put("minimum", 0)
                })
                put("y", buildJsonObject {
                    put("type", "integer")
                    put("description", "Top edge of the area in screen pixels")
                    put("minimum", 0)
                })
                put("width", buildJsonObject {
                    put("type", "integer")
                    put("description", "Area width in screen pixels")
                    put("minimum", 1)
                })
                put("height", buildJsonObject {
                    put("type", "integer")
                    put("description", "Area height in screen pixels")
                    put("minimum", 1)
                })
                put("marks", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Draw element numbers over tappable elements")
                })
                put("say", buildJsonObject {
                    put("type", "string")
                    put("description", "Short caption shown next to the cursor")
                    put("maxLength", 60)
                })
            }
        },
    )

    override val defaultPermission: ToolPermission = ToolPermission.AUTO

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val desk = control.mainDesk(context.chatId ?: "")
        val result = control.session.withOverlayHidden { desk.screenshot(region(arguments), arguments.optionalBoolean("marks") ?: false, arguments.optionalString("say")) }
        return when (result) {
            is ScreenshotResult.Failed -> ToolOutcome.error(result.reason)
            is ScreenshotResult.Captured -> {
                val file = attachments.importBytes("screenshot.jpg", result.jpeg, forModel = true)
                ToolOutcome(describeScreenshot(result), attachments = listOf(file))
            }
        }
    }

    private fun region(arguments: JsonObject): ScreenRegion {
        arguments.optionalInt("element")?.let { return ScreenRegion.Element(it) }
        val width = arguments.optionalInt("width") ?: return ScreenRegion.Full
        val height = arguments.optionalInt("height") ?: throw ToolArgumentException("An area needs both 'width' and 'height'")
        return ScreenRegion.Area(
            arguments.optionalInt("x") ?: 0,
            arguments.optionalInt("y") ?: 0,
            width,
            height,
        )
    }

    private fun describeScreenshot(result: ScreenshotResult.Captured): String =
        "Screenshot captured (${result.region.width()}x${result.region.height()}, scale ${result.scale})."

    companion object {
        const val NAME = "phone_screenshot"
    }
}

/** Performs actions on the phone: tap, type, scroll, swipe, press, open_app, open_link, wait. */
class PhoneActionTool(
    private val control: PhoneControl,
    private val attachments: AttachmentStore,
) : ContextualTool {
    override val spec: ToolSpec = ToolSpec(
        name = NAME,
        description = "Controls the user's Android phone and reports what changed. " +
            "To open any installed app call phone_action with {\"action\":\"open_app\",\"app\":\"WhatsApp\"}. " +
            "To tap or type after phone_screen, pass {\"action\":\"tap\",\"element\":3} or {\"action\":\"type\",\"element\":5,\"text\":\"hello\",\"submit\":true}. " +
            "Actions: open_app, open_link, tap, long_press, double_tap, tap_at, type, scroll, swipe, press, wait.",
        parameters = PhoneActionSchema.parameters(),
    )

    override val defaultPermission: ToolPermission = ToolPermission.AUTO

    override val timeoutMs: Long = 240_000L

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val desk = control.mainDesk(context.chatId ?: "")
        val request = PhoneRequestParser.parse(arguments)
        val report = desk.run(request, guard = null) ?: return ToolOutcome.error(PhoneControl.NOT_CONNECTED)
        val text = report.render()
        return if (report.failed) ToolOutcome.error(text) else ToolOutcome(text)
    }

    companion object {
        const val NAME = "phone_action"
    }
}
