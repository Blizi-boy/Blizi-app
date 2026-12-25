package ai.blizi.feature.settings

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.common.log.ConnectionResult
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.brain.NvidiaApi
import ai.blizi.feature.voice.FishAudioApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface TestState {
    data object Idle : TestState
    data object Running : TestState
    data class Done(val result: ConnectionResult) : TestState
}

data class SettingsUiState(
    val nvidiaKeyInput: String = "",
    val hasNvidiaKey: Boolean = false,
    val nvidiaTest: TestState = TestState.Idle,
    val fishKeyInput: String = "",
    val hasFishKey: Boolean = false,
    val voiceIdInput: String = "",
    val savedVoiceId: String = "",
    val hasVoiceId: Boolean = false,
    val fishTest: TestState = TestState.Idle,
    val addressInput: String = "",
    val savedAddress: String = "",
    val message: String? = null,
)

class SettingsViewModel(
    private val repository: SettingsRepository,
    private val nvidiaApi: NvidiaApi,
    private val fishAudioApi: FishAudioApi,
    private val log: BliziLog,
) : ViewModel() {

    private val initialStatus = repository.keyStatus.value
    private val initialAddress = repository.addressName.value
    private val initialVoiceId = repository.fishVoiceId().orEmpty()

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            hasNvidiaKey = initialStatus.hasNvidiaKey,
            hasFishKey = initialStatus.hasFishKey,
            hasVoiceId = initialStatus.hasVoiceId,
            voiceIdInput = initialVoiceId,
            savedVoiceId = initialVoiceId,
            addressInput = initialAddress,
            savedAddress = initialAddress,
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var nvidiaJob: Job? = null
    private var fishJob: Job? = null

    // ---- NVIDIA ------------------------------------------------------------------------

    fun onNvidiaKeyChange(value: String) {
        _uiState.update { it.copy(nvidiaKeyInput = value, message = null) }
    }

    fun saveNvidiaKey() {
        val key = _uiState.value.nvidiaKeyInput.trim()
        if (key.isEmpty()) {
            val msg = if (_uiState.value.hasNvidiaKey) {
                "Enter a new NVIDIA key to replace the saved one."
            } else {
                "Enter an NVIDIA API key first."
            }
            _uiState.update { it.copy(message = msg) }
            return
        }
        if (!repository.saveNvidiaApiKey(key)) {
            _uiState.update { it.copy(message = "Could not save the key in secure storage. Please try again.") }
            return
        }
        _uiState.update {
            it.copy(
                nvidiaKeyInput = "",
                hasNvidiaKey = true,
                nvidiaTest = TestState.Idle,
                message = "NVIDIA key saved in encrypted storage.",
            )
        }
        logInfo("NVIDIA API key saved to encrypted storage")
    }

    fun clearNvidiaKey() {
        repository.clearNvidiaApiKey()
        _uiState.update {
            it.copy(
                nvidiaKeyInput = "",
                hasNvidiaKey = false,
                nvidiaTest = TestState.Idle,
                message = "NVIDIA key removed.",
            )
        }
        logInfo("NVIDIA API key removed")
    }

    fun testNvidiaConnection() {
        if (_uiState.value.nvidiaTest == TestState.Running) return
        val key = _uiState.value.nvidiaKeyInput.trim().ifEmpty { repository.nvidiaApiKey().orEmpty() }
        if (key.isEmpty()) {
            _uiState.update {
                it.copy(nvidiaTest = TestState.Done(ConnectionResult.Failure("Enter an NVIDIA API key first.")))
            }
            return
        }
        nvidiaJob?.cancel()
        nvidiaJob = viewModelScope.launch {
            _uiState.update { it.copy(nvidiaTest = TestState.Running) }
            log.info(TAG, "NVIDIA connection test started")
            val result = withContext(Dispatchers.IO) { nvidiaApi.verifyKey(key) }
            _uiState.update { it.copy(nvidiaTest = TestState.Done(result)) }
            when (result) {
                is ConnectionResult.Success -> log.info(TAG, "NVIDIA connection test passed: ${result.detail}")
                is ConnectionResult.Failure -> log.warn(TAG, "NVIDIA connection test failed: ${result.reason}")
            }
        }
    }

    // ---- Fish Audio --------------------------------------------------------------------

    fun onFishKeyChange(value: String) {
        _uiState.update { it.copy(fishKeyInput = value, message = null) }
    }

    fun onVoiceIdChange(value: String) {
        _uiState.update { it.copy(voiceIdInput = value, message = null) }
    }

    fun saveFishSettings() {
        val current = _uiState.value
        val typedKey = current.fishKeyInput.trim()
        val voiceId = current.voiceIdInput.trim()

        var keySaved = false
        var voiceChanged = false

        if (typedKey.isNotEmpty()) {
            if (!repository.saveFishApiKey(typedKey)) {
                _uiState.update { it.copy(message = "Could not save the key in secure storage. Please try again.") }
                return
            }
            keySaved = true
        }
        if (voiceId != current.savedVoiceId) {
            if (!repository.saveFishVoiceId(voiceId)) {
                _uiState.update { it.copy(message = "Could not save the voice model ID. Please try again.") }
                return
            }
            voiceChanged = true
        }
        if (!keySaved && !voiceChanged) {
            val msg = if (current.hasFishKey) {
                "Enter a new Fish Audio key or change the voice model ID, then save."
            } else {
                "Enter a Fish Audio API key first."
            }
            _uiState.update { it.copy(message = msg) }
            return
        }

        val status = repository.keyStatus.value
        val parts = buildList {
            if (keySaved) add("Fish Audio key saved")
            if (voiceChanged) add(if (voiceId.isEmpty()) "voice model ID removed" else "voice model ID saved")
        }
        _uiState.update {
            it.copy(
                fishKeyInput = "",
                hasFishKey = status.hasFishKey,
                hasVoiceId = status.hasVoiceId,
                savedVoiceId = voiceId,
                fishTest = TestState.Idle,
                message = parts.joinToString(". ", postfix = "."),
            )
        }
        if (keySaved) logInfo("Fish Audio API key saved to encrypted storage")
        if (voiceChanged) logInfo("Fish Audio voice model ID updated")
    }

    fun clearFishKey() {
        repository.clearFishApiKey()
        _uiState.update {
            it.copy(
                fishKeyInput = "",
                hasFishKey = false,
                fishTest = TestState.Idle,
                message = "Fish Audio key removed.",
            )
        }
        logInfo("Fish Audio API key removed")
    }

    fun testFishConnection() {
        if (_uiState.value.fishTest == TestState.Running) return
        val current = _uiState.value
        val key = current.fishKeyInput.trim().ifEmpty { repository.fishApiKey().orEmpty() }
        val voice = current.voiceIdInput.trim().ifEmpty { repository.fishVoiceId().orEmpty() }
        if (key.isEmpty()) {
            _uiState.update {
                it.copy(fishTest = TestState.Done(ConnectionResult.Failure("Enter a Fish Audio API key first.")))
            }
            return
        }
        fishJob?.cancel()
        fishJob = viewModelScope.launch {
            _uiState.update { it.copy(fishTest = TestState.Running) }
            log.info(TAG, "Fish Audio connection test started")
            val result = withContext(Dispatchers.IO) { fishAudioApi.verify(key, voice) }
            _uiState.update { it.copy(fishTest = TestState.Done(result)) }
            when (result) {
                is ConnectionResult.Success -> log.info(TAG, "Fish Audio connection test passed: ${result.detail}")
                is ConnectionResult.Failure -> log.warn(TAG, "Fish Audio connection test failed: ${result.reason}")
            }
        }
    }

    // ---- Personality -------------------------------------------------------------------

    fun onAddressChange(value: String) {
        _uiState.update {
            it.copy(
                addressInput = value.take(SettingsRepository.MAX_ADDRESS_LENGTH),
                message = null,
            )
        }
    }

    fun saveAddress() {
        repository.setAddressName(_uiState.value.addressInput)
        val saved = repository.addressName.value
        _uiState.update {
            it.copy(
                addressInput = saved,
                savedAddress = saved,
                message = "Blizi will address you as \"$saved\".",
            )
        }
        logInfo("Preferred form of address updated")
    }

    fun onMessageShown() {
        _uiState.update { it.copy(message = null) }
    }

    private fun logInfo(message: String) {
        viewModelScope.launch { log.info(TAG, message) }
    }

    companion object {
        private const val TAG = "Settings"
    }
}
