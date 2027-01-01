package ai.blizi.feature.tools.control

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Session state for a phone-control chat: active cursor, busy state, overlay hiding. */
class PhoneUseSession {
    private val _chatId = MutableStateFlow<String?>(null)
    val chatId: StateFlow<String?> = _chatId.asStateFlow()

    var agentBusy: Boolean = false
        private set

    fun setAgentBusy(busy: Boolean) {
        agentBusy = busy
    }

    fun begin(chatId: String) {
        _chatId.value = chatId
    }

    fun say(caption: String) {
        // No-op in Blizi Phase 5; caption is passed through tool results instead of TTS.
    }

    suspend fun click(
        x: Int,
        y: Int,
        caption: String,
        perform: suspend () -> ActionResult,
    ): ActionResult {
        // Simple click without gesture animation in Phase 5
        return perform()
    }

    suspend fun doubleClick(
        x: Int,
        y: Int,
        caption: String,
        perform: suspend () -> ActionResult,
    ): ActionResult {
        return perform()
    }

    suspend fun dragging(
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        durationMs: Long,
        caption: String?,
        perform: suspend () -> ActionResult,
    ): Boolean {
        return perform() is ActionResult.Done
    }

    fun aim(x: Int, y: Int, caption: String?) {
        // No-op in Phase 5
    }

    fun takeUserNotes(chatId: String?): List<String> {
        return emptyList()
    }

    suspend fun <T> withOverlayHidden(block: suspend () -> T): T {
        return block()
    }
}
