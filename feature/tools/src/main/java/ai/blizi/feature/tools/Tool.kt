package ai.blizi.feature.tools

import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Default timeout for tool execution: 45 seconds.
 */
const val DEFAULT_TOOL_TIMEOUT_MS = 45_000L

/**
 * A single tool that the LLM can call. Each tool advertises a [spec] (JSON schema)
 * and implements [execute] to perform the action and return a [ToolOutcome].
 */
interface Tool {
    /** The JSON-Schema advertisement sent to the LLM so it knows the tool exists and its arguments. */
    val spec: ToolSpec

    /** Whether calling this tool ends the turn (true = model should not continue after this tool). */
    val endsTurn: Boolean get() = false

    /** Default permission level when no override is stored in [ToolSettings]. */
    val defaultPermission: ToolPermission get() = ToolPermission.AUTO

    /** Maximum execution time in milliseconds. */
    val timeoutMs: Long get() = DEFAULT_TOOL_TIMEOUT_MS

    /** Whether this tool can run alongside other tools in parallel. */
    val runsAlongside: Boolean get() = false

    /** Optional per-settings customization of the spec. Default returns [spec] unchanged. */
    fun spec(settings: ToolSettings): ToolSpec = spec

    /** Optional hint text shown in settings UI for this tool. */
    fun promptNote(settings: ToolSettings): String? = null

    /** Execute the tool with parsed JSON arguments. No chat context available. */
    suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome

    /**
     * Execute the tool with chat context (chatId, callId, etc.).
     * Default delegates to the 2-argument [execute]; override for context-aware tools.
     */
    suspend fun execute(
        arguments: JsonObject,
        settings: ToolSettings,
        context: ToolContext,
    ): ToolOutcome = execute(arguments, settings)
}

/**
 * A tool that only works inside an active chat. Overrides the no-context [execute]
 * to return an error; subclasses must implement the 3-argument overload.
 */
interface ContextualTool : Tool {
    override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome =
        ToolOutcome.error("This tool only works inside a chat")

    override suspend fun execute(
        arguments: JsonObject,
        settings: ToolSettings,
        context: ToolContext,
    ): ToolOutcome
}

/**
 * Context passed to context-aware tool execution.
 */
data class ToolContext(
    val chatId: String,
    val callId: String? = null,
    val isSubagent: Boolean = false,
)

/**
 * Result of tool execution.
 */
data class ToolOutcome(
    val content: String,
    val isError: Boolean = false,
    val isDenied: Boolean = false,
    val attachments: List<Any?> = emptyList(),
) {
    companion object {
        fun error(message: String) = ToolOutcome(message, isError = true)
        fun denied() =
            ToolOutcome(
                "The user declined this action. Do not retry it unless they ask.",
                isError = true,
                isDenied = true,
            )
    }
}

/** Thrown when a tool receives invalid or missing arguments. */
class ToolArgumentException(message: String) : IllegalArgumentException(message)

// ---------------------------------------------------------------------------
// JsonObject reading helpers
// ---------------------------------------------------------------------------

fun JsonObject.requireString(name: String): String =
    optionalString(name) ?: throw ToolArgumentException("A non-empty string parameter '$name' is required")

fun JsonObject.optionalString(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

fun JsonObject.optionalInt(name: String): Int? = (this[name] as? JsonPrimitive)?.intOrNull

fun JsonObject.optionalBoolean(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.optionalArray(name: String): JsonArray = this[name] as? JsonArray ?: JsonArray(emptyList())

// ---------------------------------------------------------------------------
// JsonObjectBuilder writing helpers (for building JSON Schema)
// ---------------------------------------------------------------------------

fun objectSchema(required: List<String>, properties: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties", properties)
    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
}

fun JsonObjectBuilder.stringProperty(name: String, description: String, maxLength: Int? = null) = putJsonObject(name) {
    put("type", "string")
    put("description", description)
    maxLength?.let { put("maxLength", it) }
}

fun JsonObjectBuilder.integerProperty(
    name: String,
    description: String,
    minimum: Int,
    maximum: Int,
) = putJsonObject(name) {
    put("type", "integer")
    put("description", description)
    put("minimum", minimum)
    put("maximum", maximum)
}

fun JsonObjectBuilder.booleanProperty(name: String, description: String) = putJsonObject(name) {
    put("type", "boolean")
    put("description", description)
}

fun JsonObjectBuilder.stringArrayProperty(name: String, description: String) = putJsonObject(name) {
    put("type", "array")
    put("description", description)
    putJsonObject("items") { put("type", "string") }
}
