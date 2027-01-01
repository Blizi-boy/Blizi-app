package ai.blizi.app

import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.data.secrets.SecretStore
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.brain.BliziBrain
import ai.blizi.feature.brain.NvidiaApi
import ai.blizi.feature.orb.ChatSpeaker
import ai.blizi.feature.voice.AndroidSpeakOutcome
import ai.blizi.feature.voice.FishSpeechClient
import ai.blizi.feature.voice.FishSpeechResult
import ai.blizi.feature.voice.PcmClip
import ai.blizi.feature.voice.PlaybackStats
import ai.blizi.feature.voice.SpeechInput
import ai.blizi.feature.voice.SpeechInputEvent
import ai.blizi.feature.voice.VoiceFeatures
import ai.blizi.feature.voice.VoiceSpeaker
import ai.blizi.feature.tools.Tool
import ai.blizi.feature.tools.ToolOutcome
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.ToolSpec
import android.content.SharedPreferences
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Host tests for the Phase 4 conversation/voice orchestration: listening, sending, the Fish
 * Audio -> Android TTS fallback, honest notices/errors, and cancellation on background/clear.
 * Network calls go to a local MockWebServer; no real key or phone is involved.
 */
class HomeChatViewModelTest {

    private lateinit var nvidiaServer: MockWebServer
    private lateinit var repo: SettingsRepository
    private lateinit var secrets: FakeSecretStore
    private lateinit var speech: FakeSpeechInput
    private lateinit var speaker: FakeSpeaker
    private lateinit var fish: FakeFish
    private lateinit var log: RecordingLog
    private lateinit var viewModel: HomeChatViewModel

    private val nvidiaKey = "nvapi-unit-test-key-0123456789"
    private val voiceId = "933563129e564b19a115bedd57b7406a"
    private val replyText = "Good evening, Sir. All systems are at your disposal."

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        nvidiaServer = MockWebServer().apply { start() }
        secrets = FakeSecretStore()
        repo = SettingsRepository(secrets, MapPrefs())
        speech = FakeSpeechInput()
        speaker = FakeSpeaker()
        fish = FakeFish()
        log = RecordingLog()
        viewModel = newViewModel()
    }

    @After
    fun tearDown() {
        // Cancel any request or held playback before tearing down the server/dispatcher.
        runCatching { viewModel.onAppBackgrounded() }
        runCatching { viewModel.newConversation() }
        nvidiaServer.shutdown()
        Dispatchers.resetMain()
    }

    private fun newViewModel(toolRegistry: ToolRegistry? = null): HomeChatViewModel {
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
        val api = NvidiaApi(
            client = client,
            baseUrl = nvidiaServer.url("/v1").toString(),
        )
        return HomeChatViewModel(
            repository = repo,
            brain = BliziBrain(api, toolRegistry = toolRegistry),
            log = log,
            speechInput = speech,
            fishSpeech = fish,
            speaker = speaker,
            toolRegistry = toolRegistry,
        )
    }

    private fun chatReply(text: String = replyText): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody("""{"choices":[{"message":{"role":"assistant","content":"$text"}}]}""")

    private fun phoneToolCall(): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call-1","type":"function","function":{"name":"phone_action","arguments":"{}"}}]}}]}""",
        )

    private fun awaitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        runBlocking {
            withTimeout(timeoutMs) {
                while (!condition()) delay(10)
            }
        }
    }

    /** Waits until Android TTS finished speaking and the Fish shortfall notice is in the thread. */
    private fun awaitSpokenFallback() {
        awaitUntil {
            val s = viewModel.uiState
            !s.isSending && !s.isSpeaking && s.entries.any { it.isNotice } &&
                speaker.spokenAndroid.isNotEmpty()
        }
    }

    private fun stats() = PlaybackStats(
        chunks = 2,
        nonZeroChunks = 2,
        averageLevel = 0.5f,
        maxLevel = 0.7f,
        durationMs = 100,
        sampleRateHz = 24000,
    )

    // ---- speech output ---------------------------------------------------------------------

    @Test
    fun `chat orb state marks tool execution and returns to thinking after tool completes`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val tool = object : Tool {
            override val spec = ToolSpec("phone_action", "Run phone action", buildJsonObject { put("type", "object") })
            override val defaultPermission = ToolPermission.ASK

            override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome {
                started.complete(Unit)
                release.await()
                return ToolOutcome("Action completed.")
            }
        }
        viewModel = newViewModel(ToolRegistry(listOf(tool)))
        nvidiaServer.enqueue(phoneToolCall())
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Open the app.")
        viewModel.send()
        awaitUntil { viewModel.uiState.pendingToolName == "phone_action" }
        assertFalse(viewModel.uiState.isExecuting)
        viewModel.respondToToolApproval(allowed = true)
        runBlocking { withTimeout(5_000) { started.await() } }

        assertTrue(viewModel.uiState.isSending)
        assertTrue(viewModel.uiState.isExecuting)
        assertNull(viewModel.uiState.pendingToolName)

        release.complete(Unit)
        awaitUntil { !viewModel.uiState.isSending && !viewModel.uiState.isExecuting }

        assertFalse(viewModel.uiState.isExecuting)
        assertEquals(2, nvidiaServer.requestCount)
        assertTrue(nvidiaServer.takeRequest().body.readUtf8().contains("\"name\":\"phone_action\""))
        assertTrue(nvidiaServer.takeRequest().body.readUtf8().contains("\"tool_call_id\":\"call-1\""))

        // Tool steps reach the view model's logger without leaking arguments, output or the key.
        assertTrue(log.lines.any { it == "[I/Tools] Tool start: phone_action (args=2 chars)" })
        assertTrue(log.lines.any { it.startsWith("[I/Tools] Tool success: phone_action (result=") })
        val allLogs = log.lines.joinToString("\n")
        assertFalse(allLogs.contains("Action completed."))
        assertFalse(allLogs.contains(nvidiaKey))
    }

    @Test
    fun `unusable fish key falls back to android tts with an honest notice and no key leak`() {
        // The real FishAudioApi rejects an nvapi- key locally before any request is made.
        fish.delegate = ai.blizi.feature.voice.FishAudioApi(
            client = OkHttpClient(),
            baseUrl = nvidiaServer.url("/fish").toString(),
        )
        repo.saveNvidiaApiKey(nvidiaKey)
        repo.saveFishApiKey(nvidiaKey)
        repo.saveFishVoiceId(voiceId)
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Hello Blizi")
        viewModel.send()
        awaitSpokenFallback()

        val state = viewModel.uiState
        assertFalse(state.isSending)
        assertFalse(state.isSpeaking)
        assertNull(state.lastError)
        assertEquals(3, state.entries.size)
        assertEquals(ChatSpeaker.USER, state.entries[0].speaker)
        assertEquals("Hello Blizi", state.entries[0].text)
        assertEquals(ChatSpeaker.BLIZI, state.entries[1].speaker)
        assertEquals(replyText, state.entries[1].text)

        val notice = state.entries[2]
        assertTrue(notice.isNotice)
        assertFalse(notice.isError)
        assertTrue(notice.text.startsWith("Fish Audio unavailable — This is an NVIDIA API key"))
        assertTrue(notice.text.contains("not a Fish Audio key"))
        assertTrue(notice.text.contains("Falling back to Android's built-in voice."))
        assertFalse(notice.text.contains(nvidiaKey))

        // Fish was not played; Android TTS spoke the reply instead.
        assertTrue(speaker.playedClips.isEmpty())
        assertEquals(listOf(replyText), speaker.spokenAndroid)
        assertEquals(0f, viewModel.currentAudioLevel(), 0f)

        // Only the NVIDIA brain call reached the server: the bad Fish key never hit the network.
        assertEquals(1, nvidiaServer.requestCount)
        val request = nvidiaServer.takeRequest()
        assertEquals("Bearer $nvidiaKey", request.getHeader("Authorization"))
        assertFalse(request.body.readUtf8().contains(nvidiaKey))

        // Logs describe the failure and key shape without the key itself.
        val allLogs = log.lines.joinToString("\n")
        assertTrue(allLogs.contains("Voice output: Fish Audio failed (UNUSABLE_KEY)"))
        assertFalse(allLogs.contains(nvidiaKey))
    }

    @Test
    fun `fish audio success plays pcm through the speaker and adds no notice`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        repo.saveFishApiKey("sk-fish-unit-test-secret-0123456789")
        repo.saveFishVoiceId(voiceId)
        val pcm = ByteArray(480) { (it % 100).toByte() }
        fish.result = FishSpeechResult.Audio(pcm, 24000)
        speaker.clipLevels = listOf(0.25f, 0.75f)
        speaker.clipStats = stats()
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Hello")
        viewModel.send()
        awaitUntil { speaker.playedClips.isNotEmpty() && !viewModel.uiState.isSending && !viewModel.uiState.isSpeaking }

        assertEquals(1, speaker.playedClips.size)
        val clip = speaker.playedClips.single()
        assertEquals(480, clip.pcm.size)
        assertEquals(24000, clip.sampleRate)
        assertEquals(1, clip.channels)
        assertEquals(pcm.toList(), clip.pcm.toList())
        assertEquals(listOf(0.25f, 0.75f), speaker.clipReportedLevels)
        assertTrue(speaker.spokenAndroid.isEmpty())
        assertEquals(1, fish.calls.size)
        assertEquals("sk-fish-unit-test-secret-0123456789", fish.calls.single()[0])
        assertEquals(voiceId, fish.calls.single()[1])
        assertEquals(replyText, fish.calls.single()[2])
        assertTrue(viewModel.uiState.entries.none { it.isNotice || it.isError })
        assertNull(viewModel.uiState.lastError)
        assertEquals(0f, viewModel.currentAudioLevel(), 0f)
    }

    @Test
    fun `both fish and android failing shows an error bubble naming both causes`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        repo.saveFishApiKey("sk-fish-unit-test-secret-0123456789")
        repo.saveFishVoiceId(voiceId)
        fish.result = FishSpeechResult.Failure(
            "Fish Audio rejected the key (HTTP 401). Create a new key at fish.audio → API Keys.",
            FishSpeechResult.Failure.Kind.AUTH,
        )
        speaker.androidOutcome = AndroidSpeakOutcome.Failed(
            "Android's text-to-speech engine is not available on this phone.",
        )
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Hello")
        viewModel.send()
        awaitUntil {
            val s = viewModel.uiState
            !s.isSending && !s.isSpeaking && s.entries.any { it.isError }
        }

        val state = viewModel.uiState
        assertFalse(state.isSending)
        assertFalse(state.isSpeaking)
        // The Fish shortfall is recorded as a notice and the combined failure as an error bubble.
        val notice = state.entries.single { it.isNotice }
        assertTrue(notice.text.contains("Fish Audio unavailable — Fish Audio rejected the key (HTTP 401)."))
        assertFalse(notice.isError)
        val error = state.entries.single { it.isError }
        assertEquals(ChatSpeaker.BLIZI, error.speaker)
        val expected = "I could not speak that reply aloud. Fish Audio: Fish Audio rejected the key " +
            "(HTTP 401). Create a new key at fish.audio → API Keys. Android TTS: Android's " +
            "text-to-speech engine is not available on this phone."
        assertEquals(expected, error.text)
        assertEquals(error.text, state.lastError)

        // Dismissing the error clears the orb state but keeps the bubble as a record.
        viewModel.dismissError()
        assertNull(viewModel.uiState.lastError)
        assertTrue(viewModel.uiState.entries.any { it.isError })
    }

    @Test
    fun `no fish setup at all still speaks with android tts and says what was missing`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Hello")
        viewModel.send()
        awaitSpokenFallback()

        assertTrue(fish.calls.isEmpty())
        assertEquals(listOf(replyText), speaker.spokenAndroid)
        val notice = viewModel.uiState.entries.single { it.isNotice }
        assertTrue(notice.text.contains("Fish Audio unavailable — no Fish Audio key or voice model ID is saved."))
        assertTrue(notice.text.contains("Falling back to Android's built-in voice."))
        assertNull(viewModel.uiState.lastError)
    }

    @Test
    fun `notices are never sent back to the model as conversation history`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        nvidiaServer.enqueue(chatReply("First reply."))
        nvidiaServer.enqueue(chatReply("Second reply."))

        viewModel.onInputChange("First question")
        viewModel.send()
        awaitUntil {
            viewModel.uiState.entries.any { it.isNotice } && speaker.spokenAndroid.isNotEmpty() &&
                !viewModel.uiState.isSending && !viewModel.uiState.isSpeaking
        }
        val firstBody = nvidiaServer.takeRequest().body.readUtf8()

        viewModel.onInputChange("Second question")
        viewModel.send()
        awaitUntil {
            speaker.spokenAndroid.size >= 2 &&
                viewModel.uiState.entries.count { it.speaker == ChatSpeaker.BLIZI && !it.isNotice } == 2
        }
        val secondBody = nvidiaServer.takeRequest().body.readUtf8()

        assertTrue(firstBody.contains("First question"))
        assertFalse(firstBody.contains("Fish Audio unavailable"))
        assertTrue(secondBody.contains("First question"))
        assertTrue(secondBody.contains("First reply."))
        assertTrue(secondBody.contains("Second question"))
        assertFalse(secondBody.contains("Fish Audio unavailable"))
        assertFalse(secondBody.contains("not available on this phone"))
    }

    // ---- voice input -----------------------------------------------------------------------

    @Test
    fun `microphone permission denial reports an error and never starts listening`() {
        repo.saveNvidiaApiKey(nvidiaKey)

        viewModel.onMicPermissionDenied()

        val state = viewModel.uiState
        assertFalse(state.isListening)
        assertEquals(0, speech.startCalls)
        val expected = "Microphone permission is off. Allow Microphone for Blizi in Android Settings, " +
            "then tap MIC again."
        assertEquals(expected, state.lastError)
        val notice = state.entries.single()
        assertTrue(notice.isNotice)
        assertEquals(expected, notice.text)
    }

    @Test
    fun `mic without an nvidia key explains the missing key instead of listening`() {
        viewModel.toggleListening()

        assertFalse(viewModel.uiState.isListening)
        assertEquals(0, speech.startCalls)
        assertTrue(viewModel.uiState.entries.single().text.contains("Add your NVIDIA key"))
    }

    @Test
    fun `listening shows partials, stops on second tap, and sends the final transcript`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        nvidiaServer.enqueue(chatReply())
        speaker.androidOutcome = AndroidSpeakOutcome.Spoken("android-plain", null)

        viewModel.toggleListening()
        assertTrue(viewModel.uiState.isListening)
        assertEquals(1, speech.startCalls)
        assertEquals(0, speech.stopCalls)

        speech.emit(SpeechInputEvent.Partial("Hel"))
        assertEquals("Hel", viewModel.uiState.input)
        // Typing is ignored while the recognizer owns the field.
        viewModel.onInputChange("typed")
        assertEquals("Hel", viewModel.uiState.input)

        // Second tap asks the recognizer to finish; it is still listening until the final result.
        viewModel.toggleListening()
        assertEquals(1, speech.stopCalls)
        assertTrue(viewModel.uiState.isListening)

        speech.emit(SpeechInputEvent.Final("  Hello Blizi  "))
        awaitUntil {
            val s = viewModel.uiState
            !s.isListening && !s.isSending && !s.isSpeaking && s.entries.any { it.isNotice } &&
                speaker.spokenAndroid.isNotEmpty()
        }

        val state = viewModel.uiState
        assertEquals("", state.input)
        assertEquals(ChatSpeaker.USER, state.entries[0].speaker)
        assertEquals("Hello Blizi", state.entries[0].text)
        assertEquals(replyText, state.entries[1].text)
        assertTrue(state.entries[2].isNotice)
        assertEquals(listOf(replyText), speaker.spokenAndroid)
        val body = nvidiaServer.takeRequest().body.readUtf8()
        assertTrue(body.contains("Hello Blizi"))
    }

    @Test
    fun `no match and timeout are notices without the error state`() {
        repo.saveNvidiaApiKey(nvidiaKey)

        viewModel.toggleListening()
        speech.emit(
            SpeechInputEvent.Error("I didn't catch any words. Tap MIC and try again.", fatal = false),
        )

        var state = viewModel.uiState
        assertFalse(state.isListening)
        assertNull(state.lastError)
        assertTrue(state.entries.single().isNotice)
        assertEquals("I didn't catch any words. Tap MIC and try again.", state.entries.single().text)

        viewModel.toggleListening()
        speech.emit(SpeechInputEvent.Final("   "))
        state = viewModel.uiState
        assertFalse(state.isListening)
        assertNull(state.lastError)
        assertEquals(2, state.entries.size)
        assertTrue(state.entries[1].text.contains("didn't catch any words"))
        assertEquals(0, nvidiaServer.requestCount)
    }

    @Test
    fun `fatal speech errors show a notice and the error state`() {
        repo.saveNvidiaApiKey(nvidiaKey)

        viewModel.toggleListening()
        val message = "The microphone could not be started. It may be in use by another app."
        speech.emit(SpeechInputEvent.Error(message, fatal = true))

        val state = viewModel.uiState
        assertFalse(state.isListening)
        assertEquals(message, state.lastError)
        assertTrue(state.entries.single().isNotice)
    }

    // ---- lifecycle -------------------------------------------------------------------------

    @Test
    fun `background stops listening and cancels speech including measured level`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        repo.saveFishApiKey("sk-fish-unit-test-secret-0123456789")
        repo.saveFishVoiceId(voiceId)
        fish.result = FishSpeechResult.Audio(ByteArray(2400), 24000)
        speaker.holdClip = true
        speaker.heldLevel = 0.6f
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Tell me about the evening.")
        viewModel.send()
        awaitUntil { viewModel.uiState.isSpeaking && viewModel.currentAudioLevel() > 0f }
        assertEquals(0.6f, viewModel.currentAudioLevel(), 0.0001f)
        val stopBefore = speaker.stopCalls

        viewModel.onAppBackgrounded()

        assertFalse(viewModel.uiState.isSpeaking)
        assertEquals(0f, viewModel.currentAudioLevel(), 0f)
        assertTrue(speaker.stopCalls > stopBefore)
        awaitUntil { speaker.heldJobCancelled }

        // Listening started after returning to the foreground is cancelled on the next background.
        viewModel.onAppForegrounded()
        viewModel.toggleListening()
        assertTrue(viewModel.uiState.isListening)
        viewModel.onAppBackgrounded()
        assertFalse(viewModel.uiState.isListening)
        assertEquals(1, speech.cancelCalls)
    }

    @Test
    fun `a reply arriving after backgrounding is shown but not spoken`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        speaker.androidOutcome = AndroidSpeakOutcome.Spoken("android-plain", null)
        nvidiaServer.enqueue(
            chatReply().setHeadersDelay(350, TimeUnit.MILLISECONDS),
        )

        viewModel.onInputChange("Are you there?")
        viewModel.send()
        viewModel.onAppBackgrounded()
        awaitUntil { viewModel.uiState.entries.any { it.speaker == ChatSpeaker.BLIZI && !it.isNotice } }

        assertEquals(replyText, viewModel.uiState.entries.last().text)
        assertTrue(speaker.spokenAndroid.isEmpty())
        assertTrue(speaker.playedClips.isEmpty())
        assertFalse(viewModel.uiState.isSpeaking)
        assertTrue(log.lines.any { it.contains("Voice output skipped: app is not in the foreground") })
    }

    @Test
    fun `new conversation cancels a held reply and clears bubbles and error`() {
        repo.saveNvidiaApiKey(nvidiaKey)
        repo.saveFishApiKey("sk-fish-unit-test-secret-0123456789")
        repo.saveFishVoiceId(voiceId)
        fish.result = FishSpeechResult.Audio(ByteArray(2400), 24000)
        speaker.holdClip = true
        nvidiaServer.enqueue(chatReply())

        viewModel.onInputChange("Speak at length.")
        viewModel.send()
        awaitUntil { viewModel.uiState.isSpeaking }

        viewModel.newConversation()

        val state = viewModel.uiState
        assertFalse(state.isSpeaking)
        assertTrue(state.entries.isEmpty())
        assertNull(state.lastError)
        assertEquals(0f, viewModel.currentAudioLevel(), 0f)
        awaitUntil { speaker.heldJobCancelled }
    }

    // ---- fakes -----------------------------------------------------------------------------

    private class FakeFish : FishSpeechClient {
        var delegate: FishSpeechClient? = null
        var result: FishSpeechResult = FishSpeechResult.Failure(
            "Fake Fish failure.",
            FishSpeechResult.Failure.Kind.OTHER,
        )
        val calls = CopyOnWriteArrayList<List<String>>()

        override suspend fun synthesize(fishApiKey: String, voiceId: String, text: String): FishSpeechResult {
            calls += listOf(fishApiKey, voiceId, text)
            return delegate?.synthesize(fishApiKey, voiceId, text) ?: result
        }
    }

    private class FakeSpeechInput : SpeechInput {
        var startCalls = 0
        var stopCalls = 0
        var cancelCalls = 0
        var releaseCalls = 0
        private var listener: ((SpeechInputEvent) -> Unit)? = null

        override fun start(onEvent: (SpeechInputEvent) -> Unit) {
            startCalls++
            listener = onEvent
        }

        override fun stop() {
            stopCalls++
        }

        override fun cancel() {
            cancelCalls++
            listener = null
        }

        override fun release() {
            releaseCalls++
            listener = null
        }

        fun emit(event: SpeechInputEvent) {
            listener?.invoke(event)
        }
    }

    private class FakeSpeaker : VoiceSpeaker {
        val playedClips = CopyOnWriteArrayList<PcmClip>()
        val spokenAndroid = CopyOnWriteArrayList<String>()
        val clipReportedLevels = CopyOnWriteArrayList<Float>()
        var clipStats: PlaybackStats? = PlaybackStats(0, 0, 0f, 0f, 0, 24000)
        var clipLevels: List<Float> = listOf(0.5f)
        var androidOutcome: AndroidSpeakOutcome = AndroidSpeakOutcome.Spoken("android-wav", null)
        var holdClip = false
        var heldLevel = 0.6f
        var stopCalls = 0
        var releaseCalls = 0

        @Volatile
        var heldJobCancelled = false

        override suspend fun playClip(clip: PcmClip, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): PlaybackStats? {
            playedClips += clip
            if (holdClip) {
                onLevelAndFeatures(heldLevel, VoiceFeatures.ZERO)
                val gate = CompletableDeferred<Unit>()
                try {
                    gate.await()
                } finally {
                    heldJobCancelled = true
                    onLevelAndFeatures(0f, VoiceFeatures.ZERO)
                }
                return clipStats
            }
            clipLevels.forEach { level ->
                clipReportedLevels += level
                onLevelAndFeatures(level, VoiceFeatures.ZERO)
            }
            onLevelAndFeatures(0f, VoiceFeatures.ZERO)
            return clipStats
        }

        override suspend fun speakAndroid(text: String, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): AndroidSpeakOutcome {
            spokenAndroid += text
            return androidOutcome
        }

        override fun stop() {
            stopCalls++
        }

        override fun release() {
            releaseCalls++
        }
    }

    private class RecordingLog : BliziLog {
        val lines = CopyOnWriteArrayList<String>()

        override suspend fun debug(tag: String, message: String) {
            lines += "[D/$tag] $message"
        }

        override suspend fun info(tag: String, message: String) {
            lines += "[I/$tag] $message"
        }

        override suspend fun warn(tag: String, message: String) {
            lines += "[W/$tag] $message"
        }

        override suspend fun error(tag: String, message: String, throwable: Throwable?) {
            lines += "[E/$tag] $message"
        }
    }

    private class FakeSecretStore : SecretStore {
        private val values = mutableMapOf<String, String>()

        override fun put(key: String, value: String): Boolean {
            values[key] = value
            return true
        }

        override fun get(key: String): String? = values[key]

        override fun contains(key: String): Boolean = !values[key].isNullOrEmpty()

        override fun remove(key: String) {
            values.remove(key)
        }

        override fun clear() {
            values.clear()
        }
    }

    /** Minimal in-memory SharedPreferences: the repository only stores the address name there. */
    private class MapPrefs : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removed += key
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                if (clearAll) values.clear()
                removed.forEach { values.remove(it) }
                values.putAll(pending)
                return true
            }

            override fun apply() {
                commit()
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }
}
