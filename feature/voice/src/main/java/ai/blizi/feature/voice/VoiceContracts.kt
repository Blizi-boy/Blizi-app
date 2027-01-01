package ai.blizi.feature.voice

/** Events emitted by a speech-to-text session. */
sealed interface SpeechInputEvent {
    /** Interim transcript while the user is still speaking. */
    data class Partial(val text: String) : SpeechInputEvent

    /** Final transcript; [text] can be blank if nothing was recognised. */
    data class Final(val text: String) : SpeechInputEvent

    /**
     * User-safe failure description (permission, network, silence, service missing…).
     * [fatal] is false for ordinary "nothing was caught" outcomes (no match / speech timeout),
     * which are reported as a notice without putting the orb into the error state.
     */
    data class Error(val message: String, val fatal: Boolean = true) : SpeechInputEvent
}

/**
 * Microphone-to-text input. Implementations must be driven from the main thread and must
 * report failures through [SpeechInputEvent.Error] instead of throwing.
 */
interface SpeechInput {
    fun start(onEvent: (SpeechInputEvent) -> Unit)

    /** Stops recording and waits for the final result (or an error such as "no match"). */
    fun stop()

    /** Cancels the session immediately; no further events should be delivered. */
    fun cancel()

    fun release()
}

/** Outcome of Android's built-in text-to-speech fallback. */
sealed interface AndroidSpeakOutcome {
    /**
     * [mode] is "android-wav" when the reply was synthesised to PCM WAV and played through
     * AudioTrack with measured levels, or "android-plain" when the engine only supported
     * direct speaking (no PCM to measure).
     */
    data class Spoken(val mode: String, val stats: PlaybackStats? = null) : AndroidSpeakOutcome

    data class Failed(val reason: String) : AndroidSpeakOutcome
}

/**
 * Plays speech audio and measures its real output level. Methods that emit levels are safe to
 * call from any thread; implementations switch to a background dispatcher for blocking audio work.
 */
interface VoiceSpeaker {
    /** Plays a raw PCM clip, reporting each chunk's measured 0..1 level; null if playback failed. */
    suspend fun playClip(clip: PcmClip, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): PlaybackStats?

    /** Speaks [text] with Android's built-in TTS engine, reporting real levels when PCM is available. */
    suspend fun speakAndroid(text: String, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): AndroidSpeakOutcome

    /** Stops any current playback quickly (used when the user interrupts speech). */
    fun stop()

    fun release()
}
