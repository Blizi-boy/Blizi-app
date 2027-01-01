package ai.blizi.feature.tools.control

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** Blizi's AccessibilityService: reads the screen and dispatches input gestures for phone control. */
class BliziAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        (application as? PhoneControlServiceHost)?.onAccessibilityServiceConnected(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        (application as? PhoneControlServiceHost)?.onAccessibilityServiceDisconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        (application as? PhoneControlServiceHost)?.onAccessibilityServiceDisconnected(this)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // User-initiated screen changes are recorded by PhoneControl via the service holder
    }

    override fun onInterrupt() {
        // No-op
    }
}
