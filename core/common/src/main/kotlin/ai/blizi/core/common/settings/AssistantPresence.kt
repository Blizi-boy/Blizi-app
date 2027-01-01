package ai.blizi.core.common.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tracks whether the assistant UI overlay is currently showing (used by phone control to avoid
 * tapping on Blizi's own overlays). */
class AssistantPresence {
    private val showing = MutableStateFlow(false)
    val isShowing: StateFlow<Boolean> = showing.asStateFlow()

    fun onShown() { showing.value = true }
    fun onHidden() { showing.value = false }
}
