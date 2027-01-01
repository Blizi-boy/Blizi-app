package ai.blizi.feature.tools.control

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Point
import android.os.Build
import android.provider.Settings
import android.os.PowerManager

/** A launchable app discovered on the phone. */
data class LaunchableApp(
    val packageName: String,
    val label: String,
    val component: android.content.ComponentName,
    val launchMode: Int,
)

/** Lists and matches installed apps for open_app. */
object InstalledApps {
    fun list(packageManager: PackageManager): List<LaunchableApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return infos.mapNotNull { info ->
            val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
            } catch (e: Exception) {
                packageName
            }
            val component = android.content.ComponentName(packageName, info.activityInfo.name)
            LaunchableApp(packageName, label, component, info.activityInfo.launchMode)
        }.sortedBy { it.label.lowercase() }
    }

    fun best(apps: List<LaunchableApp>, name: String): LaunchableApp? {
        val exact = apps.firstOrNull { it.label.equals(name, ignoreCase = true) ||
            it.packageName.equals(name, ignoreCase = true) }
        if (exact != null) return exact
        val contains = apps.firstOrNull { it.label.contains(name, ignoreCase = true) ||
            it.packageName.contains(name, ignoreCase = true) }
        return contains
    }

    fun isExact(app: LaunchableApp, name: String): Boolean =
        app.label.equals(name, ignoreCase = true) || app.packageName.equals(name, ignoreCase = true)

    fun alternatives(apps: List<LaunchableApp>, name: String, app: LaunchableApp): List<LaunchableApp> =
        apps.filter { it != app && (it.label.contains(name, ignoreCase = true) || it.packageName.contains(name, ignoreCase = true)) }

    fun names(apps: List<LaunchableApp>): String = apps.joinToString(", ") { it.label }
}

/** Parses links / deep links / settings URLs for open_link. */
sealed interface LinkTarget {
    data class Address(val uri: String, val mode: Mode) : LinkTarget {
        enum class Mode { VIEW, DIAL, SEND }
    }
    data class SettingsPage(val action: String, val name: String) : LinkTarget
    data class AppInfo(val app: String) : LinkTarget
}

object LinkTargets {
    const val HELP = "Use a web address (https://...), a phone number (tel:...), a deep link, or settings:page (e.g. settings:wifi, settings:app:<name>)."

    fun parse(url: String): LinkTarget? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("tel:")) return LinkTarget.Address(trimmed, LinkTarget.Address.Mode.DIAL)
        if (trimmed.startsWith("settings:")) {
            val rest = trimmed.substringAfter("settings:")
            return when {
                rest.startsWith("app:") -> LinkTarget.AppInfo(rest.substringAfter("app:"))
                else -> LinkTarget.SettingsPage("android.settings.$rest", rest)
            }
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return LinkTarget.Address(trimmed, LinkTarget.Address.Mode.VIEW)
        }
        return LinkTarget.Address(trimmed, LinkTarget.Address.Mode.VIEW)
    }
}

/** Whether the app is paused by power saving. */
object AppCopies {
    fun isPaused(packageManager: PackageManager, packageName: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val method = PackageManager::class.java.getMethod("isPackageLocked", String::class.java)
                return method.invoke(packageManager, packageName) as? Boolean == true
            } catch (_: Exception) {
                return false
            }
        }
        return false
    }

    fun canRunTwice(packageManager: PackageManager, packageName: String): Boolean = true

    fun flags(launchMode: Int): Int = when (launchMode) {
        1 -> Intent.FLAG_ACTIVITY_SINGLE_TOP
        2 -> 0x00020000 // Intent.FLAG_ACTIVITY_SINGLE_TASK
        else -> Intent.FLAG_ACTIVITY_NEW_TASK
    }

    fun activityFor(packageManager: PackageManager, intent: Intent): android.content.ComponentName? {
        return packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.let {
            android.content.ComponentName(it.packageName, it.name)
        }
    }
}

const val ANDROID_PACKAGE = "android"

/** ActionGuard: consent gating for system windows. */
fun interface ActionGuard {
    suspend fun refusal(packageName: String, step: String): String?
}

object SystemWindows {
    private val CONSENT = setOf(
        "android",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
    )
    private val SYSTEM = CONSENT + setOf("com.android.settings", "com.android.systemui")

    fun needsConsent(packageName: String): Boolean = packageName in CONSENT

    fun isClosedToSubagents(packageName: String): Boolean = packageName in SYSTEM

    val forSubagents: ActionGuard = ActionGuard { packageName, _ ->
        if (isClosedToSubagents(packageName)) "Not done: a system window is in front (permission, power saving, settings or an install). " +
            "Press back to leave it, or stop here."
        else null
    }
}

/** Caption text cleaning (max 60 chars, first person, no markdown). */
object PhoneSay {
    const val MAX_CHARS = 60

    fun clean(say: String): String {
        return say.take(MAX_CHARS)
    }
}
