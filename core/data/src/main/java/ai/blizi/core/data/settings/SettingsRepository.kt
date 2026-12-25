package ai.blizi.core.data.settings

import ai.blizi.core.data.secrets.SecretKeys
import ai.blizi.core.data.secrets.SecretStore
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    companion object {
        const val DEFAULT_ADDRESS = "Sir"
        const val MAX_ADDRESS_LENGTH = 32
        const val PREFS_NAME = "blizi_settings"
        private const val KEY_ADDRESS = "address_name"
    }
}
