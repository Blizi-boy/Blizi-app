package ai.blizi.feature.orb

import ai.blizi.feature.voice.VoiceFeatures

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
    /** True while an enabled tool is actively running. */
    val isExecuting: Boolean = false,
    val lastError: String? = null,
    /** True while the microphone is transcribing the user's speech. */
    val isListening: Boolean = false,
    /** True while Blizi's spoken reply is actually playing on the speaker. */
    val isSpeaking: Boolean = false,
    /**
     * Name of the tool the AI is asking permission to run, or null when no tool-approval dialog
     * is showing. While non-null the UI should show an Allow / Deny / Allow-for-session dialog.
     */
    val pendingToolName: String? = null,
    /** Description of the pending tool (from its tool spec), or null. */
    val pendingToolDescription: String? = null,
    /** Per-band voice features measured from the actual PCM being spoken (0..1 each). */
    val voiceFeatures: () -> VoiceFeatures = { VoiceFeatures.ZERO },
)
