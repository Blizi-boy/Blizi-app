package ai.blizi.app

import ai.blizi.core.common.BliziInfo
import ai.blizi.feature.tools.control.AccessibilityServiceLifecycle
import android.accessibilityservice.AccessibilityService
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BliziApplication : Application(), AccessibilityServiceLifecycle {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // PhoneUseSession.agentBusy is a plain Boolean, so poll it to keep the floating overlay
        // in sync with real phone work; phone tool calls also drive it directly via the decorator.
        container.floatingOverlay.observeBusy(appScope) { container.phoneControl.session.agentBusy }
        appScope.launch {
            container.log.info("App", "${BliziInfo.NAME} ${BliziInfo.VERSION} (Phase ${BliziInfo.PHASE}) started")
        }
    }

    override fun onAccessibilityServiceConnected(service: AccessibilityService) {
        container.phoneControl.attach(service)
        container.floatingOverlay.attach(service)
    }

    override fun onAccessibilityServiceDisconnected(service: AccessibilityService) {
        container.floatingOverlay.detach(service)
        container.phoneControl.detach(service)
    }
}
