package ai.blizi.feature.tools.control

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Point
import java.util.concurrent.ConcurrentHashMap

import ai.blizi.core.common.settings.AssistantPresence

/** Reads the accessibility tree from a phone host into a ScreenSnapshot. */
class ScreenReader(private val context: Context, private val assistant: AssistantPresence) {
    @Volatile
    var shown: ScreenSnapshot? = null
        private set

    private val labels = ConcurrentHashMap<String, String>()

    private companion object {
        const val LOCKED_NOTE = "the phone is locked."
        const val KEYBOARD_NOTE = "the keyboard is open and covers the bottom of the screen."
    }

    fun screenSize(host: PhoneHost): Point = Point(host.size.x, host.size.y)

    fun frontRoot(host: PhoneHost): UiNode? {
        val covered = !host.isOwnScreen && assistant.isShowing.value
        if (!covered) return host.activeRoot()
        return appBelowOverlays(host, skipOwnOverlay = covered)
    }

    private fun appBelowOverlays(host: PhoneHost, skipOwnOverlay: Boolean): UiNode? {
        var ownOverlayPending = skipOwnOverlay
        var fallback: UiNode? = null
        for (window in host.windows()) {
            if (window.kind == WindowKind.OVERLAY || window.kind == WindowKind.KEYBOARD) continue
            val root = window.root ?: continue
            if (ownOverlayPending && root.packageName == context.packageName) {
                ownOverlayPending = false
                continue
            }
            if (window.kind == WindowKind.APP) return root
            if (fallback == null) fallback = root
        }
        return fallback
    }

    fun state(host: PhoneHost): String? {
        val locked = !host.isOwnScreen &&
            context.getSystemService(KeyguardManager::class.java) is KeyguardManager &&
            (context.getSystemService(KeyguardManager::class.java) as KeyguardManager).isKeyguardLocked
        val keyboardTop = keyboardTop(host)
        val keyboard = host.windows().any { it.kind == WindowKind.KEYBOARD }
        val keyboardNote = if (keyboardTop != null) "the keyboard is open and covers the screen below y=$keyboardTop." else KEYBOARD_NOTE
        val notes = listOfNotNull(LOCKED_NOTE.takeIf { locked }, keyboardNote.takeIf { keyboard })
        return notes.takeIf { it.isNotEmpty() }?.joinToString(" ", prefix = "State: ")
    }

    fun isOwnAppInFront(host: PhoneHost): Boolean =
        !host.isOwnScreen && frontRoot(host)?.packageName == context.packageName

    @Volatile
    var shownChat: String? = null
        private set

    fun snapshotFresh(host: PhoneHost): ScreenSnapshot {
        host.forget()
        return snapshot(host)
    }

    fun windowsSummary(host: PhoneHost): String = host.windows().joinToString("; ") { window ->
        val root = window.root
        "${root?.packageName ?: "no root"} (${window.kind.label}${if (window.isActive) ", active" else ""}, ${root?.childCount ?: 0} children)"
    }.ifEmpty { "none" }

    fun keyboardTop(host: PhoneHost): Int? =
        host.windows().firstOrNull { it.kind == WindowKind.KEYBOARD }?.bounds?.top?.takeIf { it > 0 }

    fun ownInputFocused(host: PhoneHost): Boolean =
        host.windows().any { it.isFocused && it.root?.packageName == context.packageName }

    fun markShown(snapshot: ScreenSnapshot, chat: String?) {
        shown = snapshot
        shownChat = chat
    }

    fun snapshot(host: PhoneHost): ScreenSnapshot {
        val size = screenSize(host)
        val root = frontRoot(host)
        return ScreenTree.capture(root, size.x, size.y, host.cutouts, appLabel(root?.packageName), keyboardTop(host))
    }

    private fun appLabel(packageName: String?): String? {
        if (packageName == null) return null
        labels[packageName]?.let { return it.ifEmpty { null } }
        val label = runCatching {
            val packages = context.packageManager
            packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault("")
        labels[packageName] = label
        return label.ifEmpty { null }
    }

    fun probe(host: PhoneHost): ScreenProbe = ScreenTree.probe(frontRoot(host), host.size.x, host.size.y)
}
