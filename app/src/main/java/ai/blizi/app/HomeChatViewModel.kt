package ai.blizi.app

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.brain.BliziBrain
import ai.blizi.feature.brain.ChatResult
import ai.blizi.feature.brain.ChatRole
import ai.blizi.feature.brain.ChatTurn
import ai.blizi.feature.orb.ChatBubble
import ai.blizi.feature.orb.ChatSpeaker
import ai.blizi.feature.orb.ChatUiState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the Phase 3 text conversation for the Home screen.
 *
 * - The conversation survives configuration changes (it lives in a ViewModel) but is not
 *   persisted to disk or logs; closing the app starts a fresh thread.
 * - The NVIDIA key is read from [SettingsRepository] only at send time, on a background
 *   dispatcher, and is passed straight to the brain. It never enters [uiState].
 * - Message text is never logged; only lengths, model names and outcomes are.
 */
class HomeChatViewModel(
    private val repository: SettingsRepository,
    private val brain: BliziBrain,
    private val log: BliziLog,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
) : ViewModel() {

    var uiState: ChatUiState by mutableStateOf(ChatUiState())
        private set

    private var nextId = 1L
    private var conversationId = 0
    private var sendJob: Job? = null

    fun onInputChange(value: String) {
        uiState = uiState.copy(input = value.take(MAX_INPUT_LENGTH))
    }

    fun send() {
        if (uiState.isSending) return
        val text = uiState.input.trim()
        if (text.isEmpty()) return

        val withUser = uiState.copy(
            entries = uiState.entries + ChatBubble(nextId++, ChatSpeaker.USER, text),
            input = "",
            isSending = true,
            lastError = null,
        )
        uiState = withUser

        // Snapshot everything the background call needs on the main thread.
        val turns = withUser.entries.toTurns()
        val address = repository.addressName.value
        val at = now()
        val forConversation = conversationId

        sendJob?.cancel()
        sendJob = viewModelScope.launch {
            log.info(TAG, "Chat message sent (${text.length} chars); asking NVIDIA")
            val outcome = withContext(Dispatchers.IO) {
                val key = runCatching { repository.nvidiaApiKey() }
                    .onFailure { log.warnQuietly("Could not read the NVIDIA key from secure storage.") }
                    .getOrNull()
                brain.reply(
                    apiKey = key,
                    addressName = address,
                    now = at,
                    conversation = turns,
                )
            }
            // A new conversation may have been started while the call was in flight.
            if (forConversation != conversationId) return@launch

            when (outcome) {
                is ChatResult.Reply -> {
                    uiState = uiState.copy(
                        entries = uiState.entries + ChatBubble(nextId++, ChatSpeaker.BLIZI, outcome.text),
                        isSending = false,
                        lastError = null,
                    )
                    log.info(
                        TAG,
                        "Reply received (${outcome.text.length} chars, model=${outcome.model}" +
                            if (outcome.usedFallback) ", fallback=true)" else ")",
                    )
                }
                is ChatResult.Failure -> {
                    uiState = uiState.copy(
                        entries = uiState.entries + ChatBubble(
                            id = nextId++,
                            speaker = ChatSpeaker.BLIZI,
                            text = outcome.reason,
                            isError = true,
                        ),
                        isSending = false,
                        lastError = outcome.reason,
                    )
                    log.warn(TAG, "Chat request failed: ${outcome.reason}")
                }
            }
        }
    }

    /** Clears the thread and the last error; cancels an in-flight request if there is one. */
    fun newConversation() {
        val wasSending = uiState.isSending
        conversationId++
        sendJob?.cancel()
        sendJob = null
        uiState = ChatUiState(input = uiState.input)
        if (wasSending) {
            viewModelScope.launch { log.info(TAG, "Chat request cancelled; conversation cleared") }
        }
    }

    /** Dismisses the error state (orb returns to idle); the error bubble stays in the thread as a record. */
    fun dismissError() {
        if (!uiState.isSending && uiState.lastError != null) {
            uiState = uiState.copy(lastError = null)
        }
    }

    private fun List<ChatBubble>.toTurns(): List<ChatTurn> = mapNotNull { bubble ->
        if (bubble.isError || bubble.text.isBlank()) {
            null
        } else {
            ChatTurn(
                role = if (bubble.speaker == ChatSpeaker.USER) ChatRole.USER else ChatRole.ASSISTANT,
                content = bubble.text,
            )
        }
    }

    private suspend fun BliziLog.warnQuietly(message: String) {
        runCatching { warn(TAG, message) }
    }

    companion object {
        const val TAG = "Chat"
        const val MAX_INPUT_LENGTH = 4000
    }
}
