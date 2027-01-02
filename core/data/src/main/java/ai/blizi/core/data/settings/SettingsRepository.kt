package ai.blizi.core.data.settings

import ai.blizi.core.data.secrets.SecretKeys
import ai.blizi.core.data.secrets.SecretStore
import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.settings.ToolSettings
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Single access point for credentials and user preferences.
 *
 * Credentials live only in [SecretStore] (Android Keystore-encrypted). Non-secret
 * preferences live in a separate, plain SharedPreferences file. Secret values are never
 * logged by this class.
 */
class SettingsRepository(
    private val secrets: SecretStore,
    private val prefs: SharedPreferences,
) {
    data class KeyStatus(
        val hasNvidiaKey: Boolean = false,
        val hasFishKey: Boolean = false,
        val hasVoiceId: Boolean = false,
    )

    private val _keyStatus = MutableStateFlow(readKeyStatus())
    val keyStatus: StateFlow<KeyStatus> = _keyStatus.asStateFlow()

    private val _addressName = MutableStateFlow(readAddress())
    val addressName: StateFlow<String> = _addressName.asStateFlow()

    private val _tools = MutableStateFlow(readToolSettings())
    val tools: StateFlow<ToolSettings> = _tools.asStateFlow()

    fun nvidiaApiKey(): String? = secrets.get(SecretKeys.NVIDIA_API_KEY)?.trim()?.takeIf { it.isNotEmpty() }

    fun fishApiKey(): String? = secrets.get(SecretKeys.FISH_AUDIO_API_KEY)?.trim()?.takeIf { it.isNotEmpty() }

    fun fishVoiceId(): String? = secrets.get(SecretKeys.FISH_AUDIO_VOICE_ID)?.trim()?.takeIf { it.isNotEmpty() }

    /** Saves [value], or removes the entry when blank. Returns false if encryption failed. */
    fun saveNvidiaApiKey(value: String): Boolean = saveSecret(SecretKeys.NVIDIA_API_KEY, value)

    fun saveFishApiKey(value: String): Boolean = saveSecret(SecretKeys.FISH_AUDIO_API_KEY, value)

    fun saveFishVoiceId(value: String): Boolean = saveSecret(SecretKeys.FISH_AUDIO_VOICE_ID, value)

    fun clearNvidiaApiKey() {
        secrets.remove(SecretKeys.NVIDIA_API_KEY)
        refreshStatus()
    }

    fun clearFishApiKey() {
        secrets.remove(SecretKeys.FISH_AUDIO_API_KEY)
        refreshStatus()
    }

    fun clearFishVoiceId() {
        secrets.remove(SecretKeys.FISH_AUDIO_VOICE_ID)
        refreshStatus()
    }

    /** Form of address Blizi uses ("Sir" by default). Not a secret. */
    fun setAddressName(value: String) {
        val cleaned = value.trim().take(MAX_ADDRESS_LENGTH).ifEmpty { DEFAULT_ADDRESS }
        prefs.edit().putString(KEY_ADDRESS, cleaned).apply()
        _addressName.value = cleaned
    }

    /**
     * Returns the current tool permission settings (stored in SharedPreferences).
     */
    fun toolSettings(): ToolSettings = _tools.value

    /**
     * Sets the permission for a single tool and persists it.
     */
    fun setToolPermission(toolName: String, permission: ToolPermission) {
        val current = _tools.value
        val updated = current.withPermission(toolName, permission)
        val json = encodeToolSettings(updated)
        prefs.edit().putString(KEY_TOOLS, json).apply()
        _tools.value = updated
    }

    /** Returns true if the tool is not OFF (i.e., AUTO or ASK). */
    fun isToolEnabled(toolName: String, default: ToolPermission = ToolPermission.AUTO): Boolean =
        _tools.value.permission(toolName, default) != ToolPermission.OFF

    /** Current decrypted secrets, used by the log redactor. */
    fun secretSnapshot(): List<String> = listOfNotNull(nvidiaApiKey(), fishApiKey(), fishVoiceId())

    private fun saveSecret(key: String, raw: String): Boolean {
        val value = raw.trim()
        val ok = if (value.isEmpty()) {
            secrets.remove(key)
            true
        } else {
            secrets.put(key, value)
        }
        refreshStatus()
        return ok
    }

    private fun refreshStatus() {
        _keyStatus.value = readKeyStatus()
    }

    private fun readKeyStatus() = KeyStatus(
        hasNvidiaKey = nvidiaApiKey() != null,
        hasFishKey = fishApiKey() != null,
        hasVoiceId = fishVoiceId() != null,
    )

    private fun readAddress(): String =
        prefs.getString(KEY_ADDRESS, null)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_ADDRESS

    private fun readToolSettings(): ToolSettings {
        val json = prefs.getString(KEY_TOOLS, null) ?: return ToolSettings()
        return try {
            val obj = Json.parseToJsonElement(json) as JsonObject
            val perms = mutableMapOf<String, ToolPermission>()
            for ((key, value) in obj) {
                val permStr = (value as JsonPrimitive).contentOrNull ?: continue
                perms[key] = ToolPermission.valueOf(permStr)
            }
            ToolSettings(perms.toMap())
        } catch (e: Exception) {
            ToolSettings()
        }
    }

    private fun encodeToolSettings(settings: ToolSettings): String {
        val sb = StringBuilder("{")
        var first = true
        for ((name, perm) in settings.permissions) {
            if (!first) sb.append(",")
            first = false
            sb.append("\"${name}\":\"${perm.name}\"")
        }
        sb.append("}")
        return sb.toString()
    }

    companion object {
        const val DEFAULT_ADDRESS = "Sir"
        const val MAX_ADDRESS_LENGTH = 32
        const val PREFS_NAME = "blizi_settings"
        private const val KEY_ADDRESS = "address_name"
        private const val KEY_TOOLS = "tool_permissions_v2"
    }
}

