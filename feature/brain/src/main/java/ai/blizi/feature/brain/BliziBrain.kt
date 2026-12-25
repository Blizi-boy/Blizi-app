package ai.blizi.feature.brain

import java.time.LocalDateTime

/**
 * Text brain for Phase 3: builds the personality prompt, trims the conversation history and
 * applies the retry/fallback policy around [NvidiaApi.chat]:
 *
 * 1. empty or unreadable reply -> retry once with the primary model;
 * 2. still empty/unreadable, or the primary model is unavailable -> try the fallback model;
 * 3. otherwise report the failure plainly (no retry loops).
 *
 * No phone actions or tools exist yet; this class only talks to NVIDIA.
 */
class BliziBrain(
    private val api: NvidiaApi,
    private val primaryModel: String = NvidiaApi.DEFAULT_CHAT_MODEL,
    private val fallbackModel: String = NvidiaApi.DEFAULT_FALLBACK_MODEL,
) {
    suspend fun reply(
        apiKey: String?,
        addressName: String,
        now: LocalDateTime,
        conversation: List<ChatTurn>,
    ): ChatResult {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) {
            return ChatResult.Failure("No NVIDIA API key is saved. Add your key in Settings, and I can answer.")
        }
        val prepared = prepareConversation(conversation)
        if (prepared.isEmpty()) {
            return ChatResult.Failure("There is nothing to send yet.")
        }
        val systemPrompt = BliziPersonality.systemPrompt(addressName, now)

        var failure = when (val first = api.chat(key, systemPrompt, prepared, primaryModel)) {
            is NvidiaChatOutcome.Success -> return ChatResult.Reply(first.text.trim(), primaryModel)
            is NvidiaChatOutcome.Failure -> first
        }

        val retryable = failure.kind == NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY ||
            failure.kind == NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY
        if (retryable) {
            failure = when (val retry = api.chat(key, systemPrompt, prepared, primaryModel)) {
                is NvidiaChatOutcome.Success -> return ChatResult.Reply(retry.text.trim(), primaryModel)
                is NvidiaChatOutcome.Failure -> retry
            }
        }

        val canFallBack = retryable ||
            failure.kind == NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY ||
            failure.kind == NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY ||
            failure.kind == NvidiaChatOutcome.Failure.Kind.MODEL_UNAVAILABLE
        if (!canFallBack) return ChatResult.Failure(failure.reason)

        return when (val fallback = api.chat(key, systemPrompt, prepared, fallbackModel)) {
            is NvidiaChatOutcome.Success -> ChatResult.Reply(
                text = fallback.text.trim(),
                model = fallbackModel,
                usedFallback = true,
            )
            is NvidiaChatOutcome.Failure -> ChatResult.Failure(fallback.reason)
        }
    }

    companion object {
        /** Maximum number of conversation turns sent to the model (system prompt excluded). */
        const val MAX_HISTORY_TURNS = 20

        /**
         * Keeps the newest [MAX_HISTORY_TURNS] turns, drops blank entries, and ensures the
         * window starts and ends on a user turn so the model is never handed a dangling reply.
         */
        fun prepareConversation(conversation: List<ChatTurn>): List<ChatTurn> {
            val cleaned = conversation.filter { it.content.isNotBlank() }
            val window = if (cleaned.size > MAX_HISTORY_TURNS) cleaned.takeLast(MAX_HISTORY_TURNS) else cleaned
            val lastUser = window.indexOfLast { it.role == ChatRole.USER }
            if (lastUser < 0) return emptyList()
            return window.subList(0, lastUser + 1).dropWhile { it.role != ChatRole.USER }
        }
    }
}
