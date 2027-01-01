package ai.blizi.feature.tools

/**
 * Pluggable source of additional tools (e.g. MCP servers, skill-based tools).
 */
interface ToolSource {
    /** Returns the tools provided by this source. */
    fun tools(): List<Tool>

    /** Waits for the source to be ready (e.g. MCP server connection established). */
    suspend fun awaitReady()
}
