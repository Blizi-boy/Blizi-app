package ai.blizi.app

import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.brain.BliziBrain
import ai.blizi.feature.brain.ChatResult
import ai.blizi.feature.brain.ChatRole
import ai.blizi.feature.brain.ChatTurn
import ai.blizi.feature.orb.ChatBubble
import ai.blizi.feature.orb.ChatSpeaker
import ai.blizi.feature.orb.ChatUiState
import ai.blizi.feature.tools.ToolCall
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.ToolSpec
import ai.blizi.feature.voice.AndroidSpeakOutcome
import ai.blizi.feature.voice.FishKeyShape
import ai.blizi.feature.voice.FishSpeechClient
import ai.blizi.feature.voice.FishSpeechResult
import ai.blizi.feature.voice.PcmClip
import ai.blizi.feature.voice.PlaybackStats
import ai.blizi.feature.voice.SpeechInput
import ai.blizi.feature.voice.SpeechInputEvent
import ai.blizi.feature.voice.VoiceFeatures
import ai.blizi.feature.voice.VoiceSpeaker
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the Phase 4 conversation for the Home screen: text chat with the NVIDIA brain plus the
 * voice loop (speech in through Android's recognizer, speech out through Fish Audio with
 * Android TTS as fallback).
 *
 * - The conversation survives configuration changes (it lives in a ViewModel) but is not
 *   persisted to disk or logs; closing the app starts a fresh thread.
 * - The NVIDIA and Fish Audio keys are read from [SettingsRepository] only when needed, off the
 *   main thread for network calls, and are passed straight to the brain / Fish client. They never
 *   enter [uiState], logs or error messages.
 * - Message text, transcripts and reply text are never logged; only lengths, model names, key
 *   shapes and outcomes are.
 * - [audioLevel] is the measured RMS level of the speech chunks actually being written to the
 *   phone speaker. It stays 0 whenever nothing is audible; nothing here fakes a speaking level.
 */
class HomeChatViewModel(
    private val repository: SettingsRepository,
    private val brain: BliziBrain,
    private val log: BliziLog,
    private val speechInput: SpeechInput,
    private val fishSpeech: FishSpeechClient,
    private val speaker: VoiceSpeaker,
    private val voiceFeatures: () -> VoiceFeatures = { VoiceFeatures.ZERO },
    private val toolRegistry: ToolRegistry? = null,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
) : ViewModel() {

    var uiState: ChatUiState by mutableStateOf(ChatUiState())
        private set

    /** Latest measured output level (0..1) of the audio being written to the speaker. */
    @Volatile
    private var rawLevel: Float = 0f

    private var nextId = 1L
    private var conversationId = 0
    private var sendJob: Job? = null
    private var speakJob: Job? = null
    private var speechSession = 0

    /**
     * Handles user approval for ASK-permission tool calls, invoked by BliziBrain's [onApprove].
     *
     * Suspends until the Home screen answers the approval dialog (Allow / Deny / Allow for this
     * session) and returns the decision. While suspended, [uiState.pendingToolName] /
     * [uiState.pendingToolDescription] carry the call so the dialog can show it. A tool already
     * allowed for this session proceeds without a dialog.
     */
    var onToolApproval: suspend (ToolCall) -> Boolean = ::requestToolApproval

    /** The tool call the UI is currently answering, or null while no dialog is showing. */
    private var pendingCall: ToolCall? = null

    /** Tool names the user allowed for the current session (no dialog needed again). */
    private val allowedForSession = mutableSetOf<String>()

    /** Holds the deferred that [onToolApproval] suspends on until the UI answers. */
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    /**
     * Called by the UI when the user answers the pending tool-approval dialog. Completes the
     * suspended [onToolApproval] call with [allowed]; when [forSession] is true the tool is
     * allowed for the rest of this session without asking again.
     */
    fun respondToToolApproval(allowed: Boolean, forSession: Boolean = false) {
        if (forSession) pendingCall?.name?.let { allowedForSession += it }
        approvalDeferred?.complete(allowed)
    }

    private suspend fun requestToolApproval(call: ToolCall): Boolean {
        if (withContext(Dispatchers.Main.immediate) { call.name in allowedForSession }) return true
        val decision = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main.immediate) {
            pendingCall = call
            approvalDeferred = decision
            val description = toolRegistry?.find(call.name)?.spec?.description
            uiState = uiState.copy(
                pendingToolName = call.name,
                pendingToolDescription = description,
            )
        }
        return try {
            decision.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (approvalDeferred === decision) {
                    approvalDeferred = null
                    pendingCall = null
                    uiState = uiState.copy(
                        pendingToolName = null,
                        pendingToolDescription = null,
                    )
                }
            }
        }
    }

    /** True while the Home screen is started; speech is not started (and is stopped) otherwise. */
    @Volatile
    private var foreground: Boolean = true

    // ---- text input ------------------------------------------------------------------------

    fun onInputChange(value: String) {
        if (uiState.isListening) return
        uiState = uiState.copy(input = value.take(MAX_INPUT_LENGTH))
    }

    /** Real 0..1 output level measured from the audio being spoken; 0 when not speaking. */
    fun currentAudioLevel(): Float = if (uiState.isSpeaking) rawLevel.coerceIn(0f, 1f) else 0f

    // ---- voice input -----------------------------------------------------------------------

    /** Mic button: starts listening, or asks the recognizer to finish if already listening. */
    fun toggleListening() {
        if (uiState.isListening) {
            logInfo("Voice input: stop listening requested")
            speechInput.stop()
            return
        }
        if (uiState.isSending) return
        if (!repository.keyStatus.value.hasNvidiaKey) {
            addNotice("Add your NVIDIA key in Settings before using voice input.")
            return
        }
        stopSpeaking()
        uiState = uiState.copy(isListening = true, lastError = null, isSpeaking = false)
        logInfo("Voice input: listening")
        speechInput.start(::onSpeechEvent)
    }

    /** Called by the Home screen when the Android microphone permission prompt is declined. */
    fun onMicPermissionDenied() {
        val message = "Microphone permission is off. Allow Microphone for Blizi in Android Settings, " +
            "then tap MIC again."
        uiState = uiState.copy(isListening = false, lastError = message)
        addNotice(message)
        viewModelScope.launch { runCatching { log.warn(TAG, "Voice input: microphone permission denied") } }
    }

    private fun onSpeechEvent(event: SpeechInputEvent) {
        if (!uiState.isListening) return
        when (event) {
            is SpeechInputEvent.Partial -> {
                uiState = uiState.copy(input = event.text.take(MAX_INPUT_LENGTH))
            }
            is SpeechInputEvent.Final -> {
                val text = event.text.trim().take(MAX_INPUT_LENGTH)
                uiState = uiState.copy(
                    isListening = false,
                    input = if (text.isNotEmpty()) text else uiState.input,
                )
                if (text.isEmpty()) {
                    logInfo("Voice input: finished with no words")
                    addNotice("I didn't catch any words. Tap MIC and try again.")
                } else {
                    logInfo("Voice input: final transcript received (${text.length} chars)")
                    send()
                }
            }
            is SpeechInputEvent.Error -> {
                uiState = uiState.copy(isListening = false)
                addNotice(event.message)
                if (event.fatal) {
                    uiState = uiState.copy(lastError = event.message)
                    viewModelScope.launch { runCatching { log.warn(TAG, "Voice input failed: ${event.message}") } }
                } else {
                    logInfo("Voice input: ${event.message}")
                }
            }
        }
    }

    private fun cancelListening() {
        if (uiState.isListening) {
            speechInput.cancel()
            uiState = uiState.copy(isListening = false)
        }
    }

    // ---- sending ---------------------------------------------------------------------------

    fun send() {
        if (uiState.isSending || uiState.isListening) return
        val text = uiState.input.trim()
        if (text.isEmpty()) return

        // A new message interrupts any reply that is still being spoken.
        stopSpeaking()

        val withUser = uiState.copy(
            entries = uiState.entries + ChatBubble(nextId++, ChatSpeaker.USER, text),
            input = "",
            isSending = true,
            lastError = null,
            isSpeaking = false,
        )
        uiState = withUser

        // Snapshot everything the background call needs on the main thread.
        val turns = withUser.entries.toTurns()
        val address = repository.addressName.value
        val at = now()
        val forConversation = conversationId

        sendJob?.cancel()
        sendJob = viewModelScope.launch {
            log.info(TAG, "Chat message sent (${text.length} chars); asking NVIDIA")
            val outcome = withContext(Dispatchers.IO) {
                val key = runCatching { repository.nvidiaApiKey() }
                    .onFailure { log.warnQuietly("Could not read the NVIDIA key from secure storage.") }
                    .getOrNull()
                brain.reply(
                    apiKey = key,
                    addressName = address,
                    now = at,
                    conversation = turns,
                    toolSettings = repository.toolSettings(),
                    onApprove = { call -> onToolApproval(call) },
                    onToolExecution = { executing ->
                        withContext(NonCancellable + Dispatchers.Main.immediate) {
                            if (forConversation == conversationId) {
                                uiState = uiState.copy(isExecuting = executing)
                            }
                        }
                    },
                    log = log,
                )
            }
            // A new conversation may have been started while the call was in flight.
            if (forConversation != conversationId) return@launch

            when (outcome) {
                is ChatResult.Reply -> {
                    uiState = uiState.copy(
                        entries = uiState.entries + ChatBubble(nextId++, ChatSpeaker.BLIZI, outcome.text),
                        isSending = false,
                        lastError = null,
                    )
                    log.info(
                        TAG,
                        "Reply received (${outcome.text.length} chars, model=${outcome.model}" +
                            if (outcome.usedFallback) ", fallback=true)" else ")",
                    )
                    if (outcome.text.isNotBlank()) speakReply(outcome.text, forConversation)
                }
                is ChatResult.Failure -> {
                    uiState = uiState.copy(
                        entries = uiState.entries + ChatBubble(
                            id = nextId++,
                            speaker = ChatSpeaker.BLIZI,
                            text = outcome.reason,
                            isError = true,
                        ),
                        isSending = false,
                        lastError = outcome.reason,
                    )
                    log.warn(TAG, "Chat request failed: ${outcome.reason}")
                }
            }
        }
    }

    // ---- speaking --------------------------------------------------------------------------

    /**
     * Speaks [text] aloud: Fish Audio first (when a Fish key and voice model ID are saved), then
     * Android's built-in TTS. A Fish failure or an unconfigured Fish voice is reported as a
     * notice in the thread; if Android TTS fails too, the failure is shown as an error bubble and
     * the orb shows ERROR. Playback is cancelled by a new send, a new conversation, the app
     * leaving the foreground, or the view model being cleared.
     */
    private fun speakReply(text: String, forConversation: Int) {
        speakJob?.cancel()
        speakJob = viewModelScope.launch {
            val session = ++speechSession
            if (!foreground) {
                log.info(TAG, "Voice output skipped: app is not in the foreground")
                return@launch
            }
            val fishKey = runCatching { repository.fishApiKey() }.getOrNull().orEmpty().trim()
            val voiceId = runCatching { repository.fishVoiceId() }.getOrNull().orEmpty().trim()
            var fishShortfall: String

            if (fishKey.isNotEmpty() && voiceId.isNotEmpty()) {
                log.info(
                    TAG,
                    "Voice output: Fish Audio request started (${text.length} chars, key shape: " +
                        "${FishKeyShape.describe(fishKey)}, voiceIdSet=true)",
                )
                when (val speech = fishSpeech.synthesize(fishKey, voiceId, text)) {
                    is FishSpeechResult.Audio -> {
                        if (forConversation != conversationId) return@launch
                        if (!foreground) {
                            log.info(TAG, "Voice output: Fish Audio reply discarded: app is not in the foreground")
                            return@launch
                        }
                        val clip = PcmClip(pcm = speech.pcm, sampleRate = speech.sampleRate, channels = 1)
                        log.info(TAG, "Voice output: Fish Audio returned ${clip.durationMs()} ms of audio")
                        beginSpeaking()
                        val stats = try {
                            speaker.playClip(clip) { level, features ->
                                publishLevel(session, level, features)
                            }
                        } finally {
                            endSpeaking(session)
                        }
                        if (stats != null) {
                            log.info(TAG, "Voice output: Fish output played (${describe(stats)})")
                            return@launch
                        }
                        fishShortfall = "the phone could not play Fish Audio's audio"
                        log.warn(TAG, "Voice output: Fish Audio audio could not be played by this phone")
                    }
                    is FishSpeechResult.Failure -> {
                        fishShortfall = speech.reason
                        log.warn(TAG, "Voice output: Fish Audio failed (${speech.kind}): ${speech.reason}")
                    }
                }
            } else {
                fishShortfall = when {
                    fishKey.isEmpty() && voiceId.isEmpty() -> "no Fish Audio key or voice model ID is saved"
                    fishKey.isEmpty() -> "no Fish Audio key is saved"
                    else -> "no Fish Audio voice model ID is saved"
                }
                log.info(TAG, "Voice output: Fish Audio not used ($fishShortfall)")
            }

            if (forConversation != conversationId) return@launch
            if (!foreground) {
                log.info(TAG, "Voice output: Android TTS fallback skipped: app is not in the foreground")
                return@launch
            }

            log.info(TAG, "Voice output: Android TTS fallback started")
            // Report the Fish shortfall right away so it is visible while the fallback speaks
            // (and still recorded if the user interrupts playback or leaves the app).
            addNotice(
                "Fish Audio unavailable — ${sentence(fishShortfall)} " +
                    "Falling back to Android's built-in voice.",
            )
            beginSpeaking()
            val outcome = try {
                speaker.speakAndroid(text) { level, features ->
                    publishLevel(session, level, features)
                }
            } finally {
                endSpeaking(session)
            }
            if (forConversation != conversationId) return@launch
            when (outcome) {
                is AndroidSpeakOutcome.Spoken -> {
                    val statsText = outcome.stats?.let { ", ${describe(it)}" }.orEmpty()
                    log.info(TAG, "Voice output: Android TTS spoke the reply (mode=${outcome.mode}$statsText)")
                }
                is AndroidSpeakOutcome.Failed -> {
                    log.warn(TAG, "Voice output: Android TTS failed: ${outcome.reason}")
                    addVoiceError(
                        "I could not speak that reply aloud. Fish Audio: ${sentence(fishShortfall)} " +
                            "Android TTS: ${sentence(outcome.reason)}",
                    )
                }
            }
        }
    }

    private fun beginSpeaking() {
        rawLevel = 0f
        uiState = uiState.copy(isSpeaking = true)
    }

    private fun publishLevel(session: Int, level: Float, features: VoiceFeatures) {
        if (session != speechSession) return
        rawLevel = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
        uiState = uiState.copy(voiceFeatures = { features })
    }

    private fun endSpeaking(session: Int) {
        if (session != speechSession) return
        rawLevel = 0f
        if (uiState.isSpeaking) uiState = uiState.copy(isSpeaking = false)
    }

    /** Stops any speech in progress without touching the thread. */
    private fun stopSpeaking() {
        val wasSpeaking = uiState.isSpeaking
        speechSession++
        speakJob?.cancel()
        speakJob = null
        rawLevel = 0f
        if (wasSpeaking) {
            runCatching { speaker.stop() }
            uiState = uiState.copy(isSpeaking = false)
        }
    }

    /** Interrupts the reply while it is being spoken (if any). */
    fun stopVoice() {
        if (uiState.isListening) {
            speechInput.stop()
        }
        if (uiState.isSpeaking) stopSpeaking()
    }

    // ---- lifecycle / conversation ----------------------------------------------------------

    /** Home screen became visible: allow speech to start for new replies. */
    fun onAppForegrounded() {
        foreground = true
    }

    /** Home screen left the foreground: stop listening and speaking at once. */
    fun onAppBackgrounded() {
        foreground = false
        val wasListening = uiState.isListening
        val wasSpeaking = uiState.isSpeaking
        val hadVoiceJob = speakJob?.isActive == true
        if (wasListening) {
            speechInput.cancel()
            uiState = uiState.copy(isListening = false)
        }
        // Always cancel the speech job too: it may be waiting on Fish Audio before any audio plays.
        stopSpeaking()
        if (wasListening || wasSpeaking || hadVoiceJob) {
            logInfo("Voice stopped because the app left the foreground")
        }
    }

    /** Clears the thread and the last error; cancels any request, listening or speech. */
    fun newConversation() {
        val wasBusy = uiState.isSending || uiState.isListening || uiState.isSpeaking
        conversationId++
        sendJob?.cancel()
        sendJob = null
        cancelListening()
        stopSpeaking()
        // A fresh conversation starts a fresh session: tools allowed "for this session" are
        // forgotten and any pending approval dialog is cleared.
        allowedForSession.clear()
        uiState = ChatUiState(input = uiState.input)
        if (wasBusy) {
            logInfo("Chat request or voice stopped; conversation cleared")
        }
    }

    /** Dismisses the error state (orb returns to idle); the error bubble stays in the thread as a record. */
    fun dismissError() {
        if (!uiState.isSending && uiState.lastError != null) {
            uiState = uiState.copy(lastError = null)
        }
    }

    override fun onCleared() {
        sendJob?.cancel()
        speakJob?.cancel()
        sendJob = null
        speakJob = null
        runCatching { speechInput.cancel() }
        runCatching { speechInput.release() }
        runCatching { speaker.stop() }
        runCatching { speaker.release() }
        super.onCleared()
    }

    // ---- helpers ---------------------------------------------------------------------------

    private fun addNotice(message: String) {
        uiState = uiState.copy(
            entries = uiState.entries + ChatBubble(
                id = nextId++,
                speaker = ChatSpeaker.BLIZI,
                text = message,
                isNotice = true,
            ),
        )
    }

    private fun addVoiceError(message: String) {
        uiState = uiState.copy(
            entries = uiState.entries + ChatBubble(
                id = nextId++,
                speaker = ChatSpeaker.BLIZI,
                text = message,
                isError = true,
            ),
            lastError = message,
        )
    }

    private fun sentence(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?")) {
            trimmed
        } else {
            "$trimmed."
        }
    }

    private fun describe(stats: PlaybackStats): String =
        "durationMs=${stats.durationMs}, sampleRate=${stats.sampleRateHz}, chunks=${stats.chunks}, " +
            "nonZeroChunks=${stats.nonZeroChunks}, avgLevel=${level(stats.averageLevel)}, " +
            "maxLevel=${level(stats.maxLevel)}"

    private fun level(value: Float): String = String.format(Locale.US, "%.2f", value)

    private fun List<ChatBubble>.toTurns(): List<ChatTurn> = mapNotNull { bubble ->
        if (bubble.isError || bubble.isNotice || bubble.text.isBlank()) {
            null
        } else {
            ChatTurn(
                role = if (bubble.speaker == ChatSpeaker.USER) ChatRole.USER else ChatRole.ASSISTANT,
                content = bubble.text,
            )
        }
    }

    private fun logInfo(message: String) {
        viewModelScope.launch { runCatching { log.info(TAG, message) } }
    }

    private suspend fun BliziLog.warnQuietly(message: String) {
        runCatching { warn(TAG, message) }
    }

    companion object {
        const val TAG = "Chat"
        const val MAX_INPUT_LENGTH = 4000
    }
}
