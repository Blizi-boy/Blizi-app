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
    private const val MAX_NAMES = 80
    private const val MAX_ALTERNATIVES = 3
    private val WHITESPACE = Regex("\\s+")

    fun list(packageManager: PackageManager): List<LaunchableApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // Flags 0: MATCH_DEFAULT_ONLY would also require CATEGORY_DEFAULT in the launcher filter.
        val infos = packageManager.queryIntentActivities(intent, 0)
        return infos.mapNotNull { info ->
            val activity = info.activityInfo ?: return@mapNotNull null
            val packageName = activity.packageName ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(packageManager).toString().trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: packageName
            val component = android.content.ComponentName(packageName, activity.name)
            LaunchableApp(packageName, label, component, activity.launchMode)
        }.distinctBy { it.component }
            .sortedWith(
                compareBy<LaunchableApp> { normalize(it.label) }
                    .thenBy { it.packageName }
                    .thenBy { it.component.className },
            )
    }

    fun best(apps: List<LaunchableApp>, name: String): LaunchableApp? {
        val wanted = normalize(name)
        if (wanted.isEmpty()) return null
        val tight = compact(wanted)
        apps.firstOrNull {
            normalize(it.label) == wanted || it.packageName.equals(wanted, ignoreCase = true)
        }?.let { return it }
        apps.firstOrNull { compact(it.label) == tight }?.let { return it }
        return bestBy(apps.filter { normalize(it.label).startsWith(wanted) })
            ?: bestBy(apps.filter { compact(it.label).startsWith(tight) })
            ?: bestBy(apps.filter { normalize(it.label).contains(wanted) })
            ?: bestBy(apps.filter { compact(it.label).contains(tight) })
            ?: bestBy(apps.filter { it.packageName.lowercase().contains(tight) })
    }

    fun isExact(app: LaunchableApp, name: String): Boolean {
        val wanted = normalize(name)
        if (wanted.isEmpty()) return false
        return normalize(app.label) == wanted ||
            compact(app.label) == compact(wanted) ||
            app.packageName.equals(wanted, ignoreCase = true)
    }

    fun alternatives(
        apps: List<LaunchableApp>,
        name: String,
        app: LaunchableApp,
        limit: Int = MAX_ALTERNATIVES,
    ): List<LaunchableApp> {
        val wanted = normalize(name)
        if (wanted.isEmpty()) return emptyList()
        val tight = compact(wanted)
        return apps.asSequence()
            .filter { it.packageName != app.packageName }
            .filter {
                val label = normalize(it.label)
                label.contains(wanted) ||
                    compact(label).contains(tight) ||
                    it.packageName.lowercase().contains(tight)
            }
            .distinctBy { it.packageName }
            .sortedWith(
                compareBy<LaunchableApp> { normalize(it.label).length }
                    .thenBy { normalize(it.label) }
                    .thenBy { it.packageName },
            )
            .take(limit)
            .toList()
    }

    fun names(apps: List<LaunchableApp>, limit: Int = MAX_NAMES): String {
        val labels = apps.map { it.label }.distinct().sortedBy { normalize(it) }
        val shown = labels.take(limit).joinToString(", ")
        return if (labels.size > limit) "$shown, +${labels.size - limit} more" else shown
    }

    private fun bestBy(matches: List<LaunchableApp>): LaunchableApp? =
        matches.minWithOrNull(
            compareBy<LaunchableApp> { normalize(it.label).length }
                .thenBy { normalize(it.label) }
                .thenBy { it.packageName },
        )

    private fun normalize(value: String): String = value.trim().replace(WHITESPACE, " ").lowercase()

    private fun compact(value: String): String = value.filterNot { it.isWhitespace() }.lowercase()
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
        intent.component?.let { return it }
        return runCatching {
            packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.let {
                android.content.ComponentName(it.packageName, it.name)
            }
        }.getOrNull()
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
