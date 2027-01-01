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
    fun parameters(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            put("action", buildJsonObject {
                put("type", "string")
                put("description", "The action to perform: tap, long_press, double_tap, tap_at, type, scroll, scroll_to, swipe, drag, press, open_app, open_link, show_user, wait, wait_for")
            })
            put("steps", buildJsonObject {
                put("type", "array")
                put("description", "Up to ${PhoneRequestParser.MAX_STEPS} steps to perform in sequence")
                put("maxItems", PhoneRequestParser.MAX_STEPS)
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        put("action", buildJsonObject {
                            put("type", "string")
                            put("description", "Action name")
                        })
                        put("say", buildJsonObject {
                            put("type", "string")
                            put("description", "Short caption shown next to the cursor")
                            put("maxLength", 60)
                        })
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
            put("say", buildJsonObject {
                put("type", "string")
                put("description", "Short caption shown next to the cursor")
                put("maxLength", 60)
            })
        }
    }
}
