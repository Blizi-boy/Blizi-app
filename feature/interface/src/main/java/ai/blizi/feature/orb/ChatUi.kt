package ai.blizi.feature.orb

/** Who wrote a bubble in the on-screen conversation. */
enum class ChatSpeaker { USER, BLIZI }

/** One bubble in the conversation thread. Error bubbles are shown to the user but never sent back to the model. */
data class ChatBubble(
    val id: Long,
    val speaker: ChatSpeaker,
    val text: String,
    val isError: Boolean = false,
)

/** Chat state the interface renders; the app layer owns the ViewModel that produces it. */
data class ChatUiState(
    val entries: List<ChatBubble> = emptyList(),
    val input: String = "",
    val isSending: Boolean = false,
    val lastError: String? = null,
)
