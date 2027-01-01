package ai.blizi.feature.tools

import kotlinx.serialization.json.JsonObject

/**
 * The JSON-Schema advertisement for a single tool, sent to the LLM so it knows
 * the tool exists and what arguments it accepts.
 */
data class ToolSpec(
    /** Unique tool name, used by the LLM to request a call and by the registry to look up the tool. */
    val name: String,
    /** Human-readable description of what the tool does. */
    val description: String,
    /** JSON Schema object describing the tool's arguments. */
    val parameters: JsonObject,
)

/**
 * The LLM's request to invoke a tool.
 */
data class ToolCall(
    /** Unique call identifier, used to match the result back to this call. */
    val id: String,
    /** Tool name to invoke. */
    val name: String,
    /** JSON-encoded arguments string. */
    val arguments: String,
    /** Optional signature (not used by Blizi, kept for compatibility). */
    val signature: String? = null,
)
