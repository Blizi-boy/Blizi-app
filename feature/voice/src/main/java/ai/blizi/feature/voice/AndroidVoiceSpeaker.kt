package ai.blizi.feature.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Plays speech through the phone speaker:
 *
 *  - Fish replies arrive as raw 16-bit PCM and are streamed through [PcmPlayer], which measures
 *    the real level of every chunk for the speaking animation.
 *  - Android's built-in [TextToSpeech] engine is the fallback. When the engine supports
 *    `synthesizeToFile` (the usual case for Google TTS) the reply is rendered to a temporary
 *    WAV, converted to PCM and played through the same [PcmPlayer] so its real level is measured
 *    too. If only direct speaking is supported, the engine speaks the text itself and the
 *    animation runs without measured levels.
 *
 * The reply text is never logged or used in file names. Temporary WAV files are deleted right
 * after playback. Public methods are expected to be called from the main thread.
 */
class AndroidVoiceSpeaker(context: Context) : VoiceSpeaker {
    private val appContext = context.applicationContext
    private val player = PcmPlayer()
    private val counter = AtomicInteger(0)

    private var tts: TextToSpeech? = null
    private var initDeferred: CompletableDeferred<Boolean>? = null
    private var readyEngine: TextToSpeech? = null
    private var ttsFailed = false
    private var pendingUtteranceId: String? = null
    private var pendingUtterance: CompletableDeferred<String>? = null

    override suspend fun playClip(clip: PcmClip, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): PlaybackStats? =
        withContext(Dispatchers.IO) { player.play(clip, onLevelAndFeatures) }

    override suspend fun speakAndroid(text: String, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): AndroidSpeakOutcome {
        val speech = text.trim()
        if (speech.isEmpty()) return AndroidSpeakOutcome.Failed("There is no text to speak.")
        val engine = ensureTts()
            ?: return AndroidSpeakOutcome.Failed("Android's text-to-speech engine is not available on this phone.")
        if (!selectLanguage(engine)) {
            return AndroidSpeakOutcome.Failed("Android's text-to-speech engine does not support the phone's language.")
        }
        return when (val wav = synthesizeToWav(engine, speech)) {
            is WavSynthesis.Ok -> {
                try {
                    val clip = withContext(Dispatchers.IO) {
                        runCatching { PcmAudio.wavToClip(wav.file.readBytes()) }.getOrNull()
                    }
                    if (clip != null) {
                        val stats = withContext(Dispatchers.IO) { player.play(clip, onLevelAndFeatures) }
                        if (stats != null) return AndroidSpeakOutcome.Spoken("android-wav", stats)
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { runCatching { wav.file.delete() } }
                }
                // The engine produced a file this player cannot read: let it speak directly.
                speakPlain(engine, speech, onLevelAndFeatures)
            }
            WavSynthesis.Unsupported -> speakPlain(engine, speech, onLevelAndFeatures)
            is WavSynthesis.Failed -> AndroidSpeakOutcome.Failed(wav.reason)
        }
    }

    override fun stop() {
        runCatching { tts?.stop() }
    }

    override fun release() {
        pendingUtterance = null
        pendingUtteranceId = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        initDeferred = null
        readyEngine = null
        ttsFailed = false
    }

    // ---- engine setup ----------------------------------------------------------------------

    private suspend fun ensureTts(): TextToSpeech? {
        readyEngine?.let { return it }
        if (ttsFailed) return null
        val engine = tts ?: createTts()
        val deferred = initDeferred
        if (engine == null || deferred == null) {
            ttsFailed = true
            return null
        }
        val ready = withTimeoutOrNull(INIT_TIMEOUT_MS) { deferred.await() } ?: false
        if (!ready) {
            ttsFailed = true
            runCatching {
                engine.stop()
                engine.shutdown()
            }
            tts = null
            initDeferred = null
            return null
        }
        readyEngine = engine
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        }
        return engine
    }

    private fun createTts(): TextToSpeech? {
        val deferred = CompletableDeferred<Boolean>()
        val engine = try {
            TextToSpeech(appContext) { status ->
                if (!deferred.isCompleted) deferred.complete(status == TextToSpeech.SUCCESS)
            }
        } catch (_: Exception) {
            null
        }
        if (engine != null) {
            tts = engine
            initDeferred = deferred
        }
        return engine
    }

    private fun selectLanguage(engine: TextToSpeech): Boolean {
        val locales = listOf(Locale.getDefault(), Locale.UK, Locale.US).distinct()
        for (locale in locales) {
            val result = runCatching { engine.setLanguage(locale) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                return true
            }
        }
        return false
    }

    // ---- WAV synthesis (measured levels) ---------------------------------------------------

    private sealed interface WavSynthesis {
        data class Ok(val file: File) : WavSynthesis
        data object Unsupported : WavSynthesis
        data class Failed(val reason: String) : WavSynthesis
    }

    private suspend fun synthesizeToWav(engine: TextToSpeech, text: String): WavSynthesis {
        val file = try {
            withContext(Dispatchers.IO) { File.createTempFile("blizi_tts_", ".wav", appContext.cacheDir) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return WavSynthesis.Failed("Android TTS could not prepare a temporary audio file.")
        }

        val id = nextUtteranceId()
        val deferred = CompletableDeferred<String>()
        pendingUtteranceId = id
        pendingUtterance = deferred
        engine.setOnUtteranceProgressListener(utteranceListener(id, deferred))
        val queued = runCatching { engine.synthesizeToFile(text, Bundle(), file, id) }
            .getOrDefault(TextToSpeech.ERROR)
        if (queued != TextToSpeech.SUCCESS) {
            clearPending(id)
            deleteQuietly(file)
            return WavSynthesis.Unsupported
        }

        val outcome = try {
            withTimeoutOrNull(synthesisTimeoutMs(text)) { deferred.await() }
        } catch (e: CancellationException) {
            clearPending(id)
            deleteQuietly(file)
            throw e
        }
        clearPending(id)

        return when {
            outcome == DONE -> {
                val length = withContext(Dispatchers.IO) { runCatching { file.length() }.getOrDefault(0L) }
                if (length <= MIN_WAV_BYTES) {
                    deleteQuietly(file)
                    WavSynthesis.Failed("Android TTS produced no audio.")
                } else {
                    WavSynthesis.Ok(file)
                }
            }
            outcome == null -> {
                deleteQuietly(file)
                WavSynthesis.Failed("Android TTS took too long to synthesize speech.")
            }
            outcome.startsWith(ERROR_PREFIX) -> {
                deleteQuietly(file)
                val code = outcome.removePrefix(ERROR_PREFIX)
                WavSynthesis.Failed("Android TTS could not synthesize speech (error $code).")
            }
            else -> {
                deleteQuietly(file)
                WavSynthesis.Failed("Android TTS could not synthesize speech.")
            }
        }
    }

    // ---- direct speak (no PCM available) ---------------------------------------------------

    private suspend fun speakPlain(
        engine: TextToSpeech,
        text: String,
        onLevelAndFeatures: (Float, VoiceFeatures) -> Unit,
    ): AndroidSpeakOutcome {
        val id = nextUtteranceId()
        val deferred = CompletableDeferred<String>()
        pendingUtteranceId = id
        pendingUtterance = deferred
        engine.setOnUtteranceProgressListener(utteranceListener(id, deferred))
        val started = runCatching { engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) }
            .getOrDefault(TextToSpeech.ERROR)
        if (started != TextToSpeech.SUCCESS) {
            clearPending(id)
            return AndroidSpeakOutcome.Failed("Android TTS could not start speaking.")
        }
        onLevelAndFeatures(0f, VoiceFeatures.ZERO)
        val outcome = try {
            withTimeoutOrNull(plainTimeoutMs(text)) { deferred.await() }
        } finally {
            clearPending(id)
            // A cancelled or timed-out utterance must not keep talking in the background.
            if (!deferred.isCompleted) runCatching { engine.stop() }
            onLevelAndFeatures(0f, VoiceFeatures.ZERO)
        }
        return when {
            outcome == DONE -> AndroidSpeakOutcome.Spoken("android-plain", null)
            outcome == null -> AndroidSpeakOutcome.Failed("Android TTS took too long to speak.")
            outcome.startsWith(ERROR_PREFIX) -> AndroidSpeakOutcome.Failed(
                "Android TTS could not speak the reply (error ${outcome.removePrefix(ERROR_PREFIX)}).",
            )
            else -> AndroidSpeakOutcome.Failed("Android TTS could not speak the reply.")
        }
    }

    // ---- utterance plumbing ----------------------------------------------------------------

    private fun utteranceListener(id: String, deferred: CompletableDeferred<String>) =
        object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                if (utteranceId == id && !deferred.isCompleted) deferred.complete(DONE)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == id && !deferred.isCompleted) deferred.complete(ERROR_PREFIX + "unknown")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id && !deferred.isCompleted) deferred.complete(ERROR_PREFIX + errorCode)
            }
        }

    private fun clearPending(id: String) {
        if (pendingUtteranceId == id) {
            pendingUtteranceId = null
            pendingUtterance = null
        }
    }

    private fun nextUtteranceId(): String = "blizi-${counter.incrementAndGet()}"

    private suspend fun deleteQuietly(file: File) {
        withContext(NonCancellable + Dispatchers.IO) { runCatching { file.delete() } }
    }

    private fun synthesisTimeoutMs(text: String): Long = maxOf(12_000L, text.length * 120L)

    private fun plainTimeoutMs(text: String): Long = maxOf(15_000L, text.length * 300L)

    private companion object {
        const val INIT_TIMEOUT_MS = 6_000L
        const val MIN_WAV_BYTES = 44L
        const val DONE = "done"
        const val ERROR_PREFIX = "error:"
    }
}
