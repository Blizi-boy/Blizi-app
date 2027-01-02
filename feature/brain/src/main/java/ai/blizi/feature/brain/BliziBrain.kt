package ai.blizi.feature.brain

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.feature.tools.ToolCall
import ai.blizi.feature.tools.ToolContext
import ai.blizi.feature.tools.ToolOutcome
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.ToolSpec
import java.time.LocalDateTime
import kotlin.text.isNotBlank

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
     * @param log Optional logger for tool start/success/failure outcomes (names, lengths and
     *   status only; never tool arguments, tool output or conversation text).
     * @param maxToolRounds Maximum tool-call iterations before giving up (default 12).
     */
    suspend fun reply(
        apiKey: String?,
        addressName: String,
        now: LocalDateTime,
        conversation: List<ChatTurn>,
        toolSettings: ToolSettings = ToolSettings(),
        onApprove: suspend (ToolCall) -> Boolean = { false },
        maxToolRounds: Int = DEFAULT_MAX_TOOL_ROUNDS,
        onToolExecution: suspend (Boolean) -> Unit = {},
        log: BliziLog? = null,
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

        log.logBrainInfo("Calling primary model: $primaryModel with ${toolSpecs.size} tool(s)")

        val primary = runModelWithTools(
            key, systemPrompt, turns, toolSpecs, primaryModel, maxToolRounds,
            toolSettings, onApprove, onToolExecution, log,
        )

        when (primary) {
            is NvidiaChatOutcome.Success -> return ChatResult.Reply(primary.text.trim(), primaryModel)
            is NvidiaChatOutcome.Failure -> {
                log.logBrainWarn("Primary model $primaryModel failed: ${primary.reason}")
                // Retry once on transient failures; also try fallback on network errors (timeouts) and model unavailable.
                val retryable = primary.kind == NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY ||
                    primary.kind == NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY
                // Fallback on: model unavailable, network errors, or 503 Service Unavailable (transient).
                // Other 5xx (like 500) and 429 are NOT fallback - they fail immediately per test expectations.
                val tryFallback = primary.kind == NvidiaChatOutcome.Failure.Kind.MODEL_UNAVAILABLE ||
                    primary.kind == NvidiaChatOutcome.Failure.Kind.NETWORK ||
                    (primary.kind == NvidiaChatOutcome.Failure.Kind.SERVICE && primary.httpCode == 503)
                if (retryable) {
                    val retry = runModelWithTools(
                        key, systemPrompt, turns, toolSpecs, primaryModel, maxToolRounds,
                        toolSettings, onApprove, onToolExecution, log,
                    )
                    when (retry) {
                        is NvidiaChatOutcome.Success -> return ChatResult.Reply(retry.text.trim(), primaryModel)
                        is NvidiaChatOutcome.Failure -> {
                            log.logBrainWarn("Primary model retry also failed: ${retry.reason}")
                            // After retry fails, try fallback regardless of original failure type
                        }
                        is NvidiaChatOutcome.ToolCalls -> return ChatResult.Failure(
                            "Tool loop did not produce a final answer after retry.",
                        )
                    }
                } else if (tryFallback) {
                    log.logBrainWarn("Primary model failed with network error, trying fallback model")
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
        // Fallback model (poolside/laguna-xs-2.1) has NO tool support. Pass empty toolSpecs
        // so it can return a normal text reply instead of failing on unsupported tools fields.
        log.logBrainWarn("Primary model failed, trying fallback model: $fallbackModel (no tools)")

        val fallbackSystemPrompt = BliziPersonality.systemPrompt(addressName, now, emptyList())
        return when (val fallback = runModelWithTools(
            key, fallbackSystemPrompt, turns, emptyList(), fallbackModel, maxToolRounds,
            toolSettings, onApprove, onToolExecution, log,
        )) {
            is NvidiaChatOutcome.Success -> ChatResult.Reply(
                text = fallback.text.trim(),
                model = fallbackModel,
                usedFallback = true,
            )
            is NvidiaChatOutcome.Failure -> {
                log.logBrainError("Fallback model $fallbackModel failed: ${fallback.reason}")
                ChatResult.Failure(fallback.reason)
            }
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
        log: BliziLog?,
    ): NvidiaChatOutcome {
        // Keep tool history in the caller's list so a retry or fallback after a failed model
        // round resumes with the tool results instead of re-executing phone actions.
        val currentTurns = turns
        var outcome = api.chatWithTools(apiKey, systemPrompt, currentTurns, toolSpecs, model)
        var round = 1

        while (true) {
            when (outcome) {
                is NvidiaChatOutcome.Success -> {
                    log.logBrainInfo("Model $model returned text reply (round=$round, chars=${outcome.text.length}, no tool calls)")
                    return outcome
                }
                is NvidiaChatOutcome.Failure -> return outcome
                is NvidiaChatOutcome.ToolCalls -> {
                    log.logBrainInfo("Model $model requested ${outcome.calls.size} tool call(s) on round=$round: ${outcome.calls.joinToString { it.name }}")
                    // Execute each tool call
                    val executed = outcome.calls.map { call ->
                        executeToolCall(call, toolSettings, onApprove, onToolExecution, log)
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
                        log.logToolWarn(
                            "Tool loop stopped: ${outcome.calls.size} call(s) need another round but " +
                                "maxToolRounds=$maxToolRounds was reached",
                        )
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
        log: BliziLog?,
    ): Pair<ToolCall, ToolOutcome> {
        val registry = toolRegistry ?: run {
            log.logToolWarn("Tool failed: ${call.name} (no registry)")
            return call to ToolOutcome.error("No tool registry is available.")
        }

        val permission = registry.permission(call.name, toolSettings)
        when (permission) {
            ToolPermission.OFF -> {
                val why = if (registry.find(call.name) != null) "turned off" else "unknown"
                log.logToolWarn("Tool failed: ${call.name} ($why)")
                return call to ToolOutcome.error("Tool \"${call.name}\" is turned off.")
            }
            ToolPermission.ASK -> {
                if (!onApprove(call)) {
                    log.logToolWarn("Tool failed: ${call.name} (denied by user)")
                    return call to ToolOutcome.denied()
                }
            }
            ToolPermission.AUTO -> { /* proceed */ }
        }

        log.logToolInfo("Tool start: ${call.name} (args=${call.arguments.length} chars)")
        val context = ToolContext(chatId = "", callId = call.id)
        onToolExecution(true)
        val outcome = try {
            registry.run(call, toolSettings, context)
        } finally {
            onToolExecution(false)
        }
        when {
            outcome.isDenied -> log.logToolWarn(
                "Tool failed: ${call.name} (denied, result=${outcome.content.length} chars)",
            )
            outcome.isError -> log.logToolWarn(
                "Tool failed: ${call.name} (error, result=${outcome.content.length} chars)",
            )
            else -> log.logToolInfo("Tool success: ${call.name} (result=${outcome.content.length} chars)")
        }
        return call to outcome
    }

    companion object {
        /** Default tool-call rounds allowed per reply: enough for multi-step phone tasks. */
        const val DEFAULT_MAX_TOOL_ROUNDS = 12

        /** Maximum number of conversation turns sent to the model (system prompt excluded). */
        const val MAX_HISTORY_TURNS = 20

        /**
         * Keeps the newest [MAX_HISTORY_TURNS] turns, drops blank entries, and ensures the
         * window starts and ends on a user turn so the model is never handed a dangling reply.
         * Tool-call and tool-result turns are preserved.
         */
        fun prepareConversation(conversation: List<ChatTurn>): List<ChatTurn> {
            val cleaned = conversation.filter { turn ->
                val hasContent = when (turn.content) {
                    is String -> turn.content.isNotBlank()
                    is List<*> -> turn.content.isNotEmpty()
                    else -> false
                }
                hasContent || turn.toolCalls.isNotEmpty()
            }
            val window = if (cleaned.size > MAX_HISTORY_TURNS) cleaned.takeLast(MAX_HISTORY_TURNS) else cleaned
            val lastUser = window.indexOfLast { it.role == ChatRole.USER }
            if (lastUser < 0) return emptyList()
            return window.subList(0, lastUser + 1).dropWhile { it.role != ChatRole.USER }
        }
    }
}

private const val TOOL_LOG_TAG = "Tools"
private const val BRAIN_LOG_TAG = "Brain"

private suspend fun BliziLog?.logToolInfo(message: String) {
    val logger = this ?: return
    runCatching { logger.info(TOOL_LOG_TAG, message) }
}

private suspend fun BliziLog?.logToolWarn(message: String) {
    val logger = this ?: return
    runCatching { logger.warn(TOOL_LOG_TAG, message) }
}

private suspend fun BliziLog?.logBrainInfo(message: String) {
    val logger = this ?: return
    runCatching { logger.info(BRAIN_LOG_TAG, message) }
}

private suspend fun BliziLog?.logBrainWarn(message: String) {
    val logger = this ?: return
    runCatching { logger.warn(BRAIN_LOG_TAG, message) }
}

private suspend fun BliziLog?.logBrainError(message: String) {
    val logger = this ?: return
    runCatching { logger.error(BRAIN_LOG_TAG, message) }
}
