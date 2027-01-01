package ai.blizi.feature.tools.control

import ai.blizi.core.common.settings.AssistantPresence
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Orchestrates phone control: accessibility service attachment, readiness, desks per chat. */
class PhoneControl(
    private val context: Context,
    private val scope: CoroutineScope,
    private val serviceHolder: ServiceHolder,
) {
    private val desks = java.util.concurrent.ConcurrentHashMap<String, PhoneDesk>()
    val session = PhoneUseSession()
    private val reader = ScreenReader(context, serviceHolder.getAssistant())

    val connected: StateFlow<AccessibilityService?> = serviceHolder.connected

    fun attach(service: AccessibilityService) {
        serviceHolder.attach(service)
    }

    fun detach(service: AccessibilityService) {
        serviceHolder.detach(service)
    }

    fun isEnabledInSettings(): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val component = ComponentName(context, serviceHolder.serviceComponent)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == component }
    }

    fun hasOverlay(): Boolean = serviceHolder.service.value != null

    fun isReady(): Boolean = hasOverlay()

    fun mainDesk(chatId: String): PhoneDesk {
        return desks.getOrPut(chatId) {
            PhoneDesk(context, session, reader) { mainHost() }
        }
    }

    private suspend fun mainHost(): PhoneHost? {
        return withContext(Dispatchers.Main) {
            serviceHolder.service.value?.let { ServiceHost(it, scope) }
        }
    }

    companion object {
        const val NOT_CONNECTED = "Phone control is not connected. Enable Blizi's accessibility service in Settings > Accessibility."
    }
}

/** Receives AccessibilityService lifecycle callbacks from the application. */
interface AccessibilityServiceLifecycle {
    fun onAccessibilityServiceConnected(service: AccessibilityService)
    fun onAccessibilityServiceDisconnected(service: AccessibilityService)
}

/** Holds the AccessibilityService instance and lifecycle. */
class ServiceHolder {
    private val assistant = AssistantPresence()
    private val _service = MutableStateFlow<AccessibilityService?>(null)
    val service: StateFlow<AccessibilityService?> = _service.asStateFlow()
    val connected: StateFlow<AccessibilityService?> = service
    val serviceComponent: ComponentName = ComponentName("ai.blizi.app", "ai.blizi.feature.tools.control.BliziAccessibilityService")

    fun attach(service: AccessibilityService) {
        _service.value = service
        assistant.onShown()
    }

    fun detach(service: AccessibilityService) {
        if (_service.value === service) {
            _service.value = null
            assistant.onHidden()
        }
    }

    fun getAssistant(): AssistantPresence = assistant
}
