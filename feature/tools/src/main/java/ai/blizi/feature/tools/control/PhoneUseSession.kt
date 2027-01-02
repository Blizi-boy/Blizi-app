package ai.blizi.feature.tools.control

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Session state for a phone-control chat: live cursor, busy/overlay state, and stop signal. */
class PhoneUseSession {
    private val _chatId = MutableStateFlow<String?>(null)
    val chatId: StateFlow<String?> = _chatId.asStateFlow()

    private val _busy = MutableStateFlow(false)
    /** Live busy flow consumed by the floating orb and screen-effects overlay. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    /** Synchronous mirror kept for existing callers (e.g. the decorator's former poll loop). */
    val agentBusy: Boolean get() = _busy.value

    private val _cursor = MutableStateFlow(CursorState())
    /** Live cursor render state: position, press/drag pulses, caption. */
    val cursor: StateFlow<CursorState> = _cursor.asStateFlow()

    private val _overlayHidden = MutableStateFlow(false)
    /** True while screenshots are being captured; overlays must hide immediately. */
    val overlayHidden: StateFlow<Boolean> = _overlayHidden.asStateFlow()

    private val _stopRequested = MutableStateFlow(false)
    /** Set by the floating orb STOP button; checked between phone-action steps. */
    val stopRequested: StateFlow<Boolean> = _stopRequested.asStateFlow()

    fun begin(chatId: String) {
        _chatId.value = chatId
    }

    fun setAgentBusy(busy: Boolean) {
        _busy.value = busy
        if (!busy) {
            _stopRequested.value = false
            // Clear the live cursor when work ends so the orb/cursor disappear.
            _cursor.update { it.copy(visible = false, pressed = false, dragging = false, caption = null) }
        }
    }

    fun requestStop() {
        _stopRequested.value = true
    }

    fun clearStop() {
        _stopRequested.value = false
    }

    /** Updates the live cursor caption (shown on the floating orb / cursor label). */
    fun say(caption: String) {
        _cursor.update { it.copy(caption = caption, captionToken = it.captionToken + 1) }
    }

    /** Moves the live cursor to a target point, optionally setting a caption. */
    fun aim(x: Int, y: Int, caption: String?) {
        _cursor.update { it.copy(visible = true, x = x.toFloat(), y = y.toFloat()) }
        if (caption != null) {
            _cursor.update { it.copy(caption = caption, captionToken = it.captionToken + 1) }
        }
    }

    /**
     * Pulses the live cursor at (x, y) with a caption, briefly holds the press so the user can
     * see where Blizi is about to tap, then runs [perform]. Returns [perform]'s result.
     */
    suspend fun click(
        x: Int,
        y: Int,
        caption: String,
        perform: suspend () -> ActionResult,
    ): ActionResult {
        _cursor.update { it.copy(visible = true, x = x.toFloat(), y = y.toFloat()) }
        if (caption.isNotBlank()) {
            _cursor.update { it.copy(caption = caption, captionToken = it.captionToken + 1) }
        }
        _cursor.update { it.copy(pressed = true, pressToken = it.pressToken + 1) }
        delay(CLICK_PRESS_MS)
        return try {
            perform()
        } finally {
            _cursor.update { it.copy(pressed = false) }
        }
    }

    /** Two quick press pulses at (x, y) with a caption, then runs [perform]. */
    suspend fun doubleClick(
        x: Int,
        y: Int,
        caption: String,
        perform: suspend () -> ActionResult,
    ): ActionResult {
        _cursor.update { it.copy(visible = true, x = x.toFloat(), y = y.toFloat()) }
        if (caption.isNotBlank()) {
            _cursor.update { it.copy(caption = caption, captionToken = it.captionToken + 1) }
        }
        _cursor.update { it.copy(pressed = true, pressToken = it.pressToken + 1) }
        delay(CLICK_PRESS_MS)
        _cursor.update { it.copy(pressed = false) }
        delay(DOUBLE_CLICK_GAP_MS)
        _cursor.update { it.copy(pressed = true, pressToken = it.pressToken + 1) }
        delay(CLICK_PRESS_MS)
        return try {
            perform()
        } finally {
            _cursor.update { it.copy(pressed = false) }
        }
    }

    /**
     * Moves the live cursor from (fromX, fromY) to (toX, toY), marks it as dragging, runs
     * [perform], then clears the drag. Returns true iff [perform] returned [ActionResult.Done].
     */
    suspend fun dragging(
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        durationMs: Long,
        caption: String?,
        perform: suspend () -> ActionResult,
    ): Boolean {
        _cursor.update {
            it.copy(
                visible = true,
                x = fromX.toFloat(),
                y = fromY.toFloat(),
                targetX = toX.toFloat(),
                targetY = toY.toFloat(),
                dragging = true,
            )
        }
        if (!caption.isNullOrBlank()) {
            _cursor.update { it.copy(caption = caption, captionToken = it.captionToken + 1) }
        }
        return try {
            val result = perform()
            _cursor.update { it.copy(x = toX.toFloat(), y = toY.toFloat()) }
            result is ActionResult.Done
        } finally {
            _cursor.update { it.copy(dragging = false) }
        }
    }

    /**
     * Temporarily hides overlays so screenshots never capture the floating orb or edge glow.
     * Restores [overlayHidden] to false even if [block] cancels or throws.
     */
    suspend fun <T> withOverlayHidden(block: suspend () -> T): T {
        _overlayHidden.value = true
        try {
            delay(OVERLAY_HIDE_SETTLE_MS)
            return block()
        } finally {
            _overlayHidden.value = false
        }
    }

    fun takeUserNotes(chatId: String?): List<String> {
        return emptyList()
    }

    private companion object {
        const val CLICK_PRESS_MS = 120L
        const val DOUBLE_CLICK_GAP_MS = 80L
        const val OVERLAY_HIDE_SETTLE_MS = 120L
    }
}

/** Live cursor render state consumed by the floating orb and screen-effects overlay. */
data class CursorState(
    val visible: Boolean = false,
    val x: Float = 0f,
    val y: Float = 0f,
    val targetX: Float = 0f,
    val targetY: Float = 0f,
    val pressed: Boolean = false,
    val pressToken: Int = 0,
    val dragging: Boolean = false,
    val caption: String? = null,
    val captionToken: Int = 0,
)
