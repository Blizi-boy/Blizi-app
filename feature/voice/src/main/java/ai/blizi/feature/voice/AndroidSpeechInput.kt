package ai.blizi.feature.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Speech-to-text through Android's public [SpeechRecognizer] (the system recognition service,
 * normally Google's). The recognizer is created lazily on the main thread and reused across
 * attempts. No audio is recorded or stored by Blizi itself; the system service handles capture
 * and transcription and returns text only.
 */
class AndroidSpeechInput(context: Context) : SpeechInput {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var onEvent: ((SpeechInputEvent) -> Unit)? = null
    private var active = false

    override fun start(onEvent: (SpeechInputEvent) -> Unit) {
        this.onEvent = onEvent
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            active = false
            this.onEvent = null
            onEvent(
                SpeechInputEvent.Error(
                    "Speech recognition is not available on this phone. " +
                        "Check that Google's speech recognition service is installed and enabled.",
                ),
            )
            return
        }
        val rec = recognizer ?: createRecognizer().also { recognizer = it }
        if (rec == null) {
            active = false
            this.onEvent = null
            onEvent(SpeechInputEvent.Error("Speech recognition could not be started on this phone."))
            return
        }
        if (active) runCatching { rec.cancel() }
        active = true
        val started = runCatching { rec.startListening(buildIntent()) }
        if (started.isFailure) {
            active = false
            this.onEvent = null
            onEvent(
                SpeechInputEvent.Error(
                    "Speech recognition could not start. Check the microphone and try again.",
                ),
            )
        }
    }

    override fun stop() {
        if (!active) return
        runCatching { recognizer?.stopListening() }
    }

    override fun cancel() {
        active = false
        onEvent = null
        runCatching { recognizer?.cancel() }
    }

    override fun release() {
        active = false
        onEvent = null
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun createRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) return null
        val rec = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull() ?: return null
        rec.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!active) return
                    val text = firstResult(partialResults) ?: return
                    if (text.isNotBlank()) onEvent?.invoke(SpeechInputEvent.Partial(text))
                }

                override fun onResults(results: Bundle?) {
                    if (!active) return
                    active = false
                    val text = firstResult(results).orEmpty()
                    val callback = onEvent
                    onEvent = null
                    callback?.invoke(SpeechInputEvent.Final(text))
                }

                override fun onError(error: Int) {
                    if (!active) return
                    active = false
                    val callback = onEvent
                    onEvent = null
                    val quiet = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    callback?.invoke(SpeechInputEvent.Error(speechErrorMessage(error), fatal = !quiet))
                }
            },
        )
        return rec
    }

    private fun buildIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
    }

    private fun firstResult(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    companion object {
        /** Maps SpeechRecognizer error codes to short, honest, user-safe messages. */
        fun speechErrorMessage(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "Microphone permission is off. Allow Microphone for Blizi in Android Settings, then try again."
            SpeechRecognizer.ERROR_NO_MATCH ->
                "I didn't catch any words. Tap MIC and try again."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                "I didn't hear anything. Tap MIC and try again."
            SpeechRecognizer.ERROR_AUDIO ->
                "The microphone could not be started. It may be in use by another app."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Speech recognition needs a working connection, and the network request failed."
            SpeechRecognizer.ERROR_SERVER ->
                "The speech recognition service had a problem. Try again shortly."
            SpeechRecognizer.ERROR_CLIENT ->
                "Speech recognition was interrupted before it finished. Tap MIC and try again."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                "Speech recognition is busy. Wait a moment and try again."
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ->
                "Speech recognition is rate-limiting requests. Try again shortly."
            12 -> // ERROR_LANGUAGE_NOT_SUPPORTED (API 31+)
                "Speech recognition does not support the phone's language. Check the recognition language in Android Settings."
            13 -> // ERROR_LANGUAGE_UNAVAILABLE (API 31+)
                "Speech recognition has no language data for the phone's language. Check the recognition language in Android Settings."
            else -> "Speech recognition failed (error $error). Try again."
        }
    }
}
