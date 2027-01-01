package ai.blizi.feature.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Measured output statistics for one played clip. */
data class PlaybackStats(
    val chunks: Int,
    val nonZeroChunks: Int,
    val averageLevel: Float,
    val maxLevel: Float,
    val durationMs: Long,
    val sampleRateHz: Int,
)

/**
 * Streams 16-bit PCM to the phone speaker with [AudioTrack] in small chunks. Before each chunk
 * is written, the real RMS level of that chunk is measured and handed to [play]'s callback.
 * Blocking writes pace the loop to real playback, so the reported level follows the audio
 * actually being spoken.
 */
class PcmPlayer {

    /**
     * Plays [clip], calling [onLevel] with a measured 0..1 level per chunk (and 0 at the end),
     * and [onFeatures] with per-band voice features measured from the same PCM slice.
     * Returns statistics, or null when the platform refused to start playback. Cancellation
     * stops and releases the track and is rethrown.
     */
    suspend fun play(clip: PcmClip, onLevelAndFeatures: (Float, VoiceFeatures) -> Unit): PlaybackStats? {
        val channels = clip.channels.coerceIn(1, 2)
        val bytesPerFrame = 2 * channels
        if (clip.sampleRate !in 8000..96000 || clip.pcm.size < bytesPerFrame) return null
        val totalFrames = clip.pcm.size / bytesPerFrame
        val totalBytes = totalFrames * bytesPerFrame
        if (totalBytes < bytesPerFrame) return null

        val chunkFrames = max(1, clip.sampleRate * CHUNK_MS / 1000)
        val chunkBytes = chunkFrames * bytesPerFrame
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuffer: Int
        try {
            minBuffer = AudioTrack.getMinBufferSize(clip.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        } catch (_: Exception) {
            return null
        }
        if (minBuffer <= 0) return null

        val track: AudioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(clip.sampleRate)
                        .setChannelMask(mask)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuffer, chunkBytes * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            return null
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return null
        }

        var chunks = 0
        var nonZeroChunks = 0
        var sumLevel = 0f
        var maxLevel = 0f
        try {
            track.play()
            var offset = 0
            while (offset < totalBytes) {
                currentCoroutineContext().ensureActive()
                val length = min(chunkBytes, totalBytes - offset)
                val level = PcmAudio.pcmLevel(clip.pcm, offset, length)
                val features = PcmAudio.pcmFeatures(clip.pcm, offset, length, clip.sampleRate, channels)
                onLevelAndFeatures(level, features)
                chunks++
                sumLevel += level
                if (level > 0f) nonZeroChunks++
                if (level > maxLevel) maxLevel = level

                val written = track.write(clip.pcm, offset, length, AudioTrack.WRITE_BLOCKING)
                if (written < 0) return null
                if (written == 0) {
                    delay(10)
                } else {
                    offset += written
                }
            }
            onLevelAndFeatures(0f, VoiceFeatures.ZERO)

            // Blocking writes return once the data is buffered, so wait for the head to reach
            // the last frame before reporting completion (bounded as a safety net).
            val deadline = SystemClock.elapsedRealtime() + clip.durationMs() + 2000L
            while ((track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < totalFrames.toLong()) {
                currentCoroutineContext().ensureActive()
                if (SystemClock.elapsedRealtime() > deadline) break
                delay(15)
            }
            runCatching { track.stop() }
            return PlaybackStats(
                chunks = chunks,
                nonZeroChunks = nonZeroChunks,
                averageLevel = if (chunks > 0) sumLevel / chunks else 0f,
                maxLevel = maxLevel,
                durationMs = clip.durationMs(),
                sampleRateHz = clip.sampleRate,
            )
        } catch (e: CancellationException) {
            runCatching {
                track.pause()
                track.flush()
                track.stop()
            }
            throw e
        } catch (_: IllegalStateException) {
            return null
        } finally {
            onLevelAndFeatures(0f, VoiceFeatures.ZERO)
            runCatching { track.release() }
        }
    }

    companion object {
        /** Chunk length used for level measurement and pacing. */
        const val CHUNK_MS = 50
    }
}
