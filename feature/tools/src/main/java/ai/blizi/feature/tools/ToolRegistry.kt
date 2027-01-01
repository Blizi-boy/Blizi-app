package ai.blizi.feature.tools

import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/**
 * Registry of built-in and connected tools. Resolves specs, permissions, and executes
 * tool calls with timeout and error handling.
 */
class ToolRegistry(
    private val builtIn: List<Tool>,
    private val sources: List<ToolSource> = emptyList(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val builtInByName = builtIn.associateBy { it.spec.name }

    init {
        require(builtInByName.size == builtIn.size) { "Tool names must be unique" }
    }

    /** All available tools: built-ins plus connected source tools (deduplicated by name). */
    val all: List<Tool> get() = builtIn + connected().filter { it.spec.name !in builtInByName }

    /**
     * Returns the [ToolSpec] for every tool that is not [ToolPermission.OFF],
     * ready to send to the LLM.
     */
    fun specs(settings: ToolSettings): List<ToolSpec> =
        all.filter { permission(it, settings) != ToolPermission.OFF }.map { it.spec(settings) }

    /**
     * Resolves the effective permission for a tool: stored override > tool's default.
     */
    fun permission(tool: Tool, settings: ToolSettings): ToolPermission =
        settings.permission(tool.spec.name, tool.defaultPermission)

    /** Resolves the effective permission for a tool by name. */
    fun permission(toolName: String, settings: ToolSettings): ToolPermission =
        find(toolName)?.let { permission(it, settings) } ?: ToolPermission.OFF

    /** Prompt notes from all non-OFF tools, for the system prompt. */
    fun promptNotes(settings: ToolSettings): List<String> =
        all.filter { permission(it, settings) != ToolPermission.OFF }
            .mapNotNull { it.promptNote(settings) }
            .distinct()

    /** Whether a tool call ends the turn. */
    fun endsTurn(call: ToolCall): Boolean = find(call.name)?.endsTurn == true

    /**
     * Execute a tool call: look up the tool, check permission, parse arguments,
     * run with timeout, and return a [ToolOutcome].
     */
    suspend fun run(call: ToolCall, settings: ToolSettings, context: ToolContext): ToolOutcome =
        execute(call, settings, context)

    /** Waits for all connected tool sources to be ready. */
    suspend fun awaitReady() = sources.forEach { it.awaitReady() }

    /** Finds a tool by name (built-ins first, then connected sources). */
    fun find(name: String): Tool? = builtInByName[name] ?: connected().firstOrNull { it.spec.name == name }

    // ---------------------------------------------------------------------------
    // Internal execution
    // ---------------------------------------------------------------------------

    private suspend fun execute(call: ToolCall, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val tool = find(call.name)
            ?: return ToolOutcome.error(
                "Tool \"${call.name}\" does not exist or is turned off. Available tools: " +
                    "${specs(settings).joinToString { it.name }}. " +
                    "Pick one of them or answer without a tool.",
            )

        if (permission(tool, settings) == ToolPermission.OFF) {
            return ToolOutcome.error(
                "Tool \"${call.name}\" is turned off. Enable it in Settings → Tools.",
            )
        }

        val arguments = parseArguments(call.arguments)
            ?: return ToolOutcome.error("Arguments are not a JSON object: ${call.arguments.take(200)}")

        return try {
            withTimeout(tool.timeoutMs) { tool.execute(arguments, settings, context) }
        } catch (e: TimeoutCancellationException) {
            ToolOutcome.error("Tool did not respond within ${tool.timeoutMs / 1000} s")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ToolArgumentException) {
            ToolOutcome.error(e.message.orEmpty())
        } catch (e: IOException) {
            ToolOutcome.error("Network error: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: SerializationException) {
            ToolOutcome.error("Service returned an unexpected response: ${e.message}")
        } catch (e: IllegalStateException) {
            ToolOutcome.error(e.message ?: e.javaClass.simpleName)
        } catch (e: Exception) {
            ToolOutcome.error("Tool failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun connected(): List<Tool> = sources.flatMap { it.tools() }

    private fun parseArguments(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw.ifBlank { "{}" }) as? JsonObject }.getOrNull()

    private companion object {
        const val ARGUMENT_PREVIEW_CHARS = 200
    }
}
