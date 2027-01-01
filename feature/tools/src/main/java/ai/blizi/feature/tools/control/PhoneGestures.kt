package ai.blizi.feature.tools.control

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo

/** Dispatches gestures through AccessibilityService. */
object PhoneGestures {
    const val TAP_MS = 100L
    const val LONG_PRESS_MS = 500L
    const val DOUBLE_TAP_GAP_MS = 200L

    fun tap(service: AccessibilityService, x: Int, y: Int): Boolean = false
    fun longPress(service: AccessibilityService, x: Int, y: Int, durationMs: Long): Boolean = false
    fun swipe(service: AccessibilityService, fromX: Int, fromY: Int, toX: Int, toY: Int, durationMs: Long): Boolean = false
    fun enter(service: AccessibilityService): Boolean = false
}
