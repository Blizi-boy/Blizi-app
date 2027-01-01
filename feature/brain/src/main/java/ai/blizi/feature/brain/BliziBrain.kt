package ai.blizi.feature.brain

import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.feature.tools.ToolCall
import ai.blizi.feature.tools.ToolContext
import ai.blizi.feature.tools.ToolOutcome
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.ToolSpec
import java.time.LocalDateTime

/**
 * Text brain: builds the personality prompt, trims the conversation history, applies the
 * retry/fallback policy around [NvidiaApi], and runs the AI tool-selection loop.
 *
 * Tool loop:
 * 1. Call [NvidiaApi.chatWithTools] with tool specs from [ToolRegistry].
 * 2. If the model returns tool calls, check each tool's permission:
 *    - [ToolPermission.AUTO] → execute immediately via [ToolRegistry.run]
 *    - [ToolPermission.ASK] → ask the caller (via [onApprove]) before executing
 *    - [ToolPermission.OFF] → return an error outcome
 * 3. Append each tool result as a TOOL turn and call the model again.
 * 4. Repeat until the model returns plain text or max iterations are reached.
 *
 * No tool is executed without the caller's explicit approval when permission is ASK.
 */
class BliziBrain(
    private val api: NvidiaApi,
    private val toolRegistry: ToolRegistry? = null,
    private val primaryModel: String = NvidiaApi.DEFAULT_CHAT_MODEL,
    private val fallbackModel: String = NvidiaApi.DEFAULT_FALLBACK_MODEL,
) {
    /**
     * Sends [conversation] to NVIDIA with tool support. If the model requests tool calls,
     * executes them (subject to [onApprove] for ASK-permission tools) and feeds results back
     * until the model gives a final text answer.
     *
     * @param toolSettings Current persisted tool permissions (from [SettingsRepository]).
     * @param onApprove Suspends awaiting user approval for ASK-permission tools. Returns true
     *   to allow the call, false to deny. Only invoked when [toolRegistry] is non-null and a
     *   tool's effective permission is ASK.
     * @param maxToolRounds Maximum tool-call iterations before giving up (default 5).
     */
    suspend fun reply(
        apiKey: String?,
        addressName: String,
        now: LocalDateTime,
        conversation: List<ChatTurn>,
        toolSettings: ToolSettings = ToolSettings(),
        onApprove: suspend (ToolCall) -> Boolean = { false },
        maxToolRounds: Int = 5,
        onToolExecution: suspend (Boolean) -> Unit = {},
    ): ChatResult {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) {
            return ChatResult.Failure("No NVIDIA API key is saved. Add your key in Settings, and I can answer.")
        }
        val prepared = prepareConversation(conversation)
        if (prepared.isEmpty()) {
            return ChatResult.Failure("There is nothing to send yet.")
        }
        val toolSpecs = toolRegistry?.specs(toolSettings) ?: emptyList()
        val systemPrompt = BliziPersonality.systemPrompt(addressName, now, toolSpecs)
        val turns = prepared.toMutableList()

        // ---- Primary model ------------------------------------------------------------------

        val primary = runModelWithTools(
            key, systemPrompt, turns, toolSpecs, primaryModel, maxToolRounds,
            toolSettings, onApprove, onToolExecution,
        )

        when (primary) {
            is NvidiaChatOutcome.Success -> return ChatResult.Reply(primary.text.trim(), primaryModel)
            is NvidiaChatOutcome.Failure -> {
                // Retry once on transient failures
                val retryable = primary.kind == NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY ||
                    primary.kind == NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY
                if (retryable) {
                    val retry = runModelWithTools(
                        key, systemPrompt, turns, toolSpecs, primaryModel, maxToolRounds,
                        toolSettings, onApprove, onToolExecution,
                    )
                    when (retry) {
                        is NvidiaChatOutcome.Success -> return ChatResult.Reply(retry.text.trim(), primaryModel)
                        is NvidiaChatOutcome.Failure -> {
                            // Try fallback below
                        }
                        is NvidiaChatOutcome.ToolCalls -> return ChatResult.Failure(
                            "Tool loop did not produce a final answer after retry.",
                        )
                    }
                } else if (primary.kind == NvidiaChatOutcome.Failure.Kind.MODEL_UNAVAILABLE) {
                    // Try fallback below
                } else {
                    return ChatResult.Failure(primary.reason)
                }
            }
            is NvidiaChatOutcome.ToolCalls -> return ChatResult.Failure(
                "Tool loop did not produce a final answer on the primary model.",
            )
        }

        // ---- Fallback model -----------------------------------------------------------------

        return when (val fallback = runModelWithTools(
            key, systemPrompt, turns, toolSpecs, fallbackModel, maxToolRounds,
            toolSettings, onApprove, onToolExecution,
        )) {
            is NvidiaChatOutcome.Success -> ChatResult.Reply(
                text = fallback.text.trim(),
                model = fallbackModel,
                usedFallback = true,
            )
            is NvidiaChatOutcome.Failure -> ChatResult.Failure(fallback.reason)
            is NvidiaChatOutcome.ToolCalls -> ChatResult.Failure(
                "Tool loop did not produce a final answer on the fallback model.",
            )
        }
    }

    /**
     * Calls [NvidiaApi.chatWithTools] and, if the model requests tool calls, executes them and
     * feeds results back until the model produces a final text answer or maxToolRounds is
     * reached. Returns the final [NvidiaChatOutcome].
     */
    private suspend fun runModelWithTools(
        apiKey: String,
        systemPrompt: String,
        turns: MutableList<ChatTurn>,
        toolSpecs: List<ToolSpec>,
        model: String,
        maxToolRounds: Int,
        toolSettings: ToolSettings,
        onApprove: suspend (ToolCall) -> Boolean,
        onToolExecution: suspend (Boolean) -> Unit,
    ): NvidiaChatOutcome {
        var currentTurns = turns.toMutableList()
        var outcome = api.chatWithTools(apiKey, systemPrompt, currentTurns, toolSpecs, model)
        var round = 1

        while (true) {
            when (outcome) {
                is NvidiaChatOutcome.Success -> return outcome
                is NvidiaChatOutcome.Failure -> return outcome
                is NvidiaChatOutcome.ToolCalls -> {
                    // Execute each tool call
                    val executed = outcome.calls.map { call ->
                        executeToolCall(call, toolSettings, onApprove, onToolExecution)
                    }

                    // Append assistant turn with tool calls
                    currentTurns.add(ChatTurn(ChatRole.ASSISTANT, "", toolCalls = outcome.calls))

                    // Append each tool result as a TOOL turn
                    executed.forEach { (call, toolOutcome) ->
                        currentTurns.add(
                            ChatTurn(
                                role = ChatRole.TOOL,
                                content = toolOutcome.content,
                                toolCallId = call.id,
                            ),
                        )
                    }

                    // End-turn tools return their result directly; other tools continue the loop.
                    val allEndTurn = outcome.calls.all { toolRegistry?.endsTurn(it) == true }
                    if (allEndTurn) {
                        return NvidiaChatOutcome.Success(executed.joinToString("\n") { it.second.content })
                    }
                    if (round >= maxToolRounds) {
                        return NvidiaChatOutcome.Failure(
                            "Tool results need another model round but the limit was reached.",
                            NvidiaChatOutcome.Failure.Kind.OTHER,
                        )
                    }

                    // Call the model again with tool results in the conversation
                    outcome = api.chatWithTools(apiKey, systemPrompt, currentTurns, toolSpecs, model)
                    round++
                }
            }
        }
    }

    /**
     * Executes a single tool call, respecting permissions. Returns the original [ToolCall]
     * paired with its [ToolOutcome].
     */
    private suspend fun executeToolCall(
        call: ToolCall,
        toolSettings: ToolSettings,
        onApprove: suspend (ToolCall) -> Boolean,
        onToolExecution: suspend (Boolean) -> Unit,
    ): Pair<ToolCall, ToolOutcome> {
        val registry = toolRegistry ?: return call to ToolOutcome.error("No tool registry is available.")

        val permission = registry.permission(call.name, toolSettings)
        when (permission) {
            ToolPermission.OFF -> return call to ToolOutcome.error("Tool \"${call.name}\" is turned off.")
            ToolPermission.ASK -> {
                if (!onApprove(call)) {
                    return call to ToolOutcome.denied()
                }
            }
            ToolPermission.AUTO -> { /* proceed */ }
        }

        val context = ToolContext(chatId = "", callId = call.id)
        onToolExecution(true)
        val outcome = try {
            registry.run(call, toolSettings, context)
        } finally {
            onToolExecution(false)
        }
        return call to outcome
    }

    companion object {
        /** Maximum number of conversation turns sent to the model (system prompt excluded). */
        const val MAX_HISTORY_TURNS = 20

        /**
         * Keeps the newest [MAX_HISTORY_TURNS] turns, drops blank entries, and ensures the
         * window starts and ends on a user turn so the model is never handed a dangling reply.
         * Tool-call and tool-result turns are preserved.
         */
        fun prepareConversation(conversation: List<ChatTurn>): List<ChatTurn> {
            val cleaned = conversation.filter { it.content.isNotBlank() || it.toolCalls.isNotEmpty() }
            val window = if (cleaned.size > MAX_HISTORY_TURNS) cleaned.takeLast(MAX_HISTORY_TURNS) else cleaned
            val lastUser = window.indexOfLast { it.role == ChatRole.USER }
            if (lastUser < 0) return emptyList()
            return window.subList(0, lastUser + 1).dropWhile { it.role != ChatRole.USER }
        }
    }
}
