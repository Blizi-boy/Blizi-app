package ai.blizi.feature.tools.phone

import ai.blizi.feature.tools.control.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Builds the JSON schema for phone_action. */
object PhoneActionSchema {
    private fun JsonObjectBuilder.addStepProperties() {
        put("action", buildJsonObject {
            put("type", "string")
            put("description", "Action name: open_app, open_link, tap, long_press, double_tap, tap_at, type, scroll, scroll_to, swipe, drag, press, show_user, wait, wait_for. For type, also set text.")
        })
        put("app", buildJsonObject {
            put("type", "string")
            put("description", "App name or package for open_app (e.g. \"WhatsApp\", \"Instagram\", \"Settings\")")
        })
        put("url", buildJsonObject {
            put("type", "string")
            put("description", "URL or deep link for open_link")
        })
        put("element", buildJsonObject {
            put("type", "integer")
            put("description", "Element number from phone_screen for tap, long_press, double_tap, type, or scroll")
        })
        put("text", buildJsonObject {
            put("type", "string")
            put("description", "Required for action=\"type\": the characters to type (also give element, or tap the input field first). For tap/scroll_to/wait_for: visible text to find.")
        })
        put("id", buildJsonObject {
            put("type", "string")
            put("description", "Optional view resource id selector without package")
        })
        put("role", buildJsonObject {
            put("type", "string")
            put("description", "Optional role selector: Button, Input, Switch, Checkbox, List, Image, Item, Text")
        })
        put("submit", buildJsonObject {
            put("type", "boolean")
            put("description", "Press Enter/Search after typing (for action=\"type\")")
        })
        put("direction", buildJsonObject {
            put("type", "string")
            put("enum", buildJsonArray {
                add(JsonPrimitive("up"))
                add(JsonPrimitive("down"))
                add(JsonPrimitive("left"))
                add(JsonPrimitive("right"))
            })
            put("description", "Direction for scroll or scroll_to")
        })
        put("key", buildJsonObject {
            put("type", "string")
            put("enum", buildJsonArray {
                add(JsonPrimitive("back"))
                add(JsonPrimitive("home"))
                add(JsonPrimitive("recents"))
                add(JsonPrimitive("notifications"))
                add(JsonPrimitive("quick_settings"))
                add(JsonPrimitive("lock_screen"))
                add(JsonPrimitive("screenshot"))
            })
            put("description", "System key for action=\"press\"")
        })
        put("x", buildJsonObject { put("type", "integer"); put("description", "X coordinate in pixels") })
        put("y", buildJsonObject { put("type", "integer"); put("description", "Y coordinate in pixels") })
        put("from_x", buildJsonObject { put("type", "integer"); put("description", "Swipe start X") })
        put("from_y", buildJsonObject { put("type", "integer"); put("description", "Swipe start Y") })
        put("to_x", buildJsonObject { put("type", "integer"); put("description", "Swipe end X") })
        put("to_y", buildJsonObject { put("type", "integer"); put("description", "Swipe end Y") })
        put("duration_ms", buildJsonObject { put("type", "integer"); put("description", "Duration in ms for swipe/drag") })
        put("ms", buildJsonObject { put("type", "integer"); put("description", "Milliseconds to wait for action=\"wait\"") })
        put("say", buildJsonObject {
            put("type", "string")
            put("description", "Short caption shown next to the cursor")
            put("maxLength", 60)
        })
    }

    fun parameters(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            addStepProperties()
            put("steps", buildJsonObject {
                put("type", "array")
                put("description", "Up to ${PhoneRequestParser.MAX_STEPS} steps to perform in sequence")
                put("maxItems", PhoneRequestParser.MAX_STEPS)
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        addStepProperties()
                    }
                }
            })
            put("observe", buildJsonObject {
                put("type", "string")
                put("enum", buildJsonArray {
                    add(JsonPrimitive("screen"))
                    add(JsonPrimitive("changes"))
                    add(JsonPrimitive("screenshot"))
                    add(JsonPrimitive("none"))
                })
                put("description", "What to observe after executing: screen (full read), changes (diff only), screenshot (image), none")
            })
            put("on_error", buildJsonObject {
                put("type", "string")
                put("enum", buildJsonArray {
                    add(JsonPrimitive("stop"))
                    add(JsonPrimitive("continue"))
                })
                put("description", "Whether to stop on first error or continue")
            })
            put("return_to_chat", buildJsonObject {
                put("type", "boolean")
                put("description", "Whether to return to the chat after the action")
            })
        }
    }
}
