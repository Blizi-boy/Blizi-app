package ai.blizi.feature.orb

/** Who wrote a bubble in the on-screen conversation. */
enum class ChatSpeaker { USER, BLIZI }

/**
 * One bubble in the conversation thread. Error and notice bubbles are shown to the user but
 * never sent back to the model as conversation history.
 */
data class ChatBubble(
    val id: Long,
    val speaker: ChatSpeaker,
    val text: String,
    val isError: Boolean = false,
    val isNotice: Boolean = false,
)

/** Chat and voice state the interface renders; the app layer owns the ViewModel that produces it. */
data class ChatUiState(
    val entries: List<ChatBubble> = emptyList(),
    val input: String = "",
    val isSending: Boolean = false,
    val lastError: String? = null,
    /** True while the microphone is transcribing the user's speech. */
    val isListening: Boolean = false,
    /** True while Blizi's spoken reply is actually playing on the speaker. */
    val isSpeaking: Boolean = false,
)
