package ai.blizi.feature.brain

/** Who authored a turn of the text conversation. Only user and assistant turns go to NVIDIA. */
enum class ChatRole(val wire: String) {
    USER("user"),
    ASSISTANT("assistant"),
}

data class ChatTurn(val role: ChatRole, val content: String)

/** Result of asking the brain for a reply. Messages never contain credentials. */
sealed interface ChatResult {
    data class Reply(
        val text: String,
        val model: String,
        val usedFallback: Boolean = false,
    ) : ChatResult

    data class Failure(val reason: String) : ChatResult
}

/** Raw result of a single NVIDIA chat completion call, before retry/fallback decisions. */
internal sealed interface NvidiaChatOutcome {
    data class Success(val text: String) : NvidiaChatOutcome

    data class Failure(val reason: String, val kind: Kind) : NvidiaChatOutcome {
        enum class Kind {
            EMPTY_REPLY,
            UNREADABLE_REPLY,
            MODEL_UNAVAILABLE,
            AUTH,
            RATE_LIMITED,
            SERVICE,
            NETWORK,
            OTHER,
        }
    }
}
