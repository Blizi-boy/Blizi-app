package ai.blizi.core.common.settings

/**
 * Permission level for a tool, determining how the LLM can use it.
 *
 * - [OFF]: Tool is disabled entirely. It won't appear in the LLM's available tool specs,
 *   and any attempt to call it returns an error.
 * - [ASK]: The tool requires explicit user approval before each invocation.
 * - [AUTO]: The tool can run automatically without asking the user (default).
 */
enum class ToolPermission { OFF, ASK, AUTO }

/**
 * Persisted per-tool permission overrides.
 *
 * Key = tool name (`tool.spec.name`), value = [ToolPermission].
 * An empty map means every tool falls back to its own `defaultPermission` (typically `AUTO`).
 */
data class ToolSettings(
    val permissions: Map<String, ToolPermission> = emptyMap(),
) {
    /**
     * Resolves the effective permission for a tool: stored override if present,
     * otherwise the tool's own default.
     */
    fun permission(toolName: String, default: ToolPermission): ToolPermission =
        permissions[toolName] ?: default

    /** Returns a copy with one tool's permission updated. */
    fun withPermission(toolName: String, permission: ToolPermission) =
        copy(permissions = permissions + (toolName to permission))
}
