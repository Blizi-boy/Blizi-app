package ai.blizi.feature.brain

import ai.blizi.feature.tools.ToolCall

/** Who authored a turn of the text conversation. Only user and assistant turns go to NVIDIA. */
enum class ChatRole(val wire: String) {
    USER("user"),
    ASSISTANT("assistant"),
    TOOL("tool"),
}

/** Content part of a message - either text or an image (OpenAI-compatible format). */
sealed interface ContentPart {
    data class Text(val text: String) : ContentPart
    data class ImageUrl(val imageUrl: ImageUrlData) : ContentPart
    data class ImageUrlData(val url: String, val detail: String = "auto")
}

data class ChatTurn(
    val role: ChatRole,
    /** Message content: plain text or mixed text + images (OpenAI-compatible format). */
    val content: Any, // String or List<ContentPart>
    /** Tool calls requested by the assistant (set on ASSISTANT turns only). */
    val toolCalls: List<ToolCall> = emptyList(),
    /** The tool call this result corresponds to (set on TOOL turns only). */
    val toolCallId: String? = null,
) {
    /** Convenience factory for text-only turns. */
    companion object {
        fun text(role: ChatRole, text: String): ChatTurn = ChatTurn(role, text)
        fun withImage(role: ChatRole, text: String, imageBase64: String, detail: String = "auto"): ChatTurn {
            val parts = listOf(
                ContentPart.Text(text),
                ContentPart.ImageUrl(ContentPart.ImageUrlData("data:image/jpeg;base64,$imageBase64", detail))
            )
            return ChatTurn(role, parts)
        }
    }
}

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

    /** The model requested one or more tool calls instead of (or in addition to) text. */
    data class ToolCalls(val calls: List<ToolCall>) : NvidiaChatOutcome

    data class Failure(
        val reason: String,
        val kind: Kind,
        val httpCode: Int = 0, // exact HTTP status code when applicable (e.g., 503 for service unavailable)
    ) : NvidiaChatOutcome {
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
