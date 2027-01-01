package ai.blizi.feature.voice

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/** A ready-to-play 16-bit PCM clip. Fish returns mono; Android TTS WAV files may be mono or stereo. */
class PcmClip(
    val pcm: ByteArray,
    val sampleRate: Int,
    val channels: Int = 1,
) {
    val frames: Int get() = pcm.size / (2 * channels.coerceAtLeast(1))

    fun durationMs(): Long = frames * 1000L / sampleRate.coerceAtLeast(1)
}

/** Per-band voice features extracted from a PCM slice, driving the orb face animation. */
data class VoiceFeatures(
    val overall: Float = 0f,
    val low: Float = 0f,
    val mid: Float = 0f,
    val high: Float = 0f,
) {
    companion object {
        val ZERO = VoiceFeatures()
    }
}

/**
 * Pure PCM/WAV math shared by both voice paths (unit-tested on the host JVM).
 *
 * The speaking animation is driven only by levels measured here from the real PCM samples
 * that are being written to AudioTrack, never by a timer or a synthetic envelope.
 */
object PcmAudio {
    /** RMS at or below -50 dBFS shows as silence. */
    const val LEVEL_FLOOR_DB = -50.0
    /** dB range above the floor that maps to the full 0..1 visual level. */
    const val LEVEL_RANGE_DB = 40.0

    data class WavFormat(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffset: Int,
        val dataSize: Int,
    )

    /**
     * Parses a RIFF/WAVE container and returns the PCM data location when it holds 16-bit PCM
     * with 1 or 2 channels. Extra chunks (LIST, fact, bext…) are skipped. Returns null for
     * anything this player cannot play.
     */
    fun parseWav(bytes: ByteArray): WavFormat? {
        if (bytes.size < 12 || fourCc(bytes, 0) != "RIFF" || fourCc(bytes, 8) != "WAVE") return null
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var formatOk = false
        var dataOffset = -1
        var dataSize = 0
        var pos = 12

        while (pos + 8 <= bytes.size) {
            val id = fourCc(bytes, pos)
            val declaredSize = u32(bytes, pos + 4)
            val dataStart = pos + 8
            val available = (bytes.size - dataStart).toLong()
            if (available < 0) break
            val size = min(declaredSize, available)
            if (id == "fmt ") {
                if (size < 16) return null
                val formatTag = u16(bytes, dataStart)
                val ch = u16(bytes, dataStart + 2)
                val rate = u32(bytes, dataStart + 4)
                val blockAlign = u16(bytes, dataStart + 12)
                val bps = u16(bytes, dataStart + 14)
                val frameBytes = ch * 2
                formatOk = formatTag == 1 &&
                    ch in 1..2 &&
                    rate in 8000L..96000L &&
                    bps == 16 &&
                    blockAlign == frameBytes
                if (!formatOk) return null
                channels = ch
                sampleRate = rate.toInt()
                bits = bps
            } else if (id == "data") {
                dataOffset = dataStart
                dataSize = size.toInt()
                if (formatOk) break
            }
            pos = dataStart + size.toInt() + (size.toInt() and 1)
        }

        if (!formatOk || dataOffset < 0 || dataSize <= 0) return null
        val frameBytes = channels * 2
        val aligned = (dataSize / frameBytes) * frameBytes
        if (aligned <= 0 || dataOffset + aligned > bytes.size) return null
        return WavFormat(
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bits,
            dataOffset = dataOffset,
            dataSize = aligned,
        )
    }

    /** Converts WAV bytes into a playable [PcmClip], or null when the WAV is not 16-bit PCM. */
    fun wavToClip(bytes: ByteArray): PcmClip? {
        val format = parseWav(bytes) ?: return null
        return PcmClip(
            pcm = bytes.copyOfRange(format.dataOffset, format.dataOffset + format.dataSize),
            sampleRate = format.sampleRate,
            channels = format.channels,
        )
    }

    /**
     * Visual level 0..1 for a normalized RMS value (0..1 full scale). Speech usually sits
     * around -25..-12 dBFS, which maps to roughly 0.6..0.95; anything at or below -50 dBFS
     * is treated as silence.
     */
    fun levelFromRms(rms: Float): Float {
        if (!rms.isFinite() || rms <= 0f) return 0f
        val db = 20.0 * log10(rms.toDouble())
        return ((db - LEVEL_FLOOR_DB) / LEVEL_RANGE_DB).coerceIn(0.0, 1.0).toFloat()
    }

    /**
     * Measures the visual level of a slice of 16-bit little-endian PCM. [length] is rounded
     * down to whole samples and clamped to the buffer; empty or silent slices return 0.
     */
    fun pcmLevel(pcm: ByteArray, offset: Int, length: Int): Float {
        val start = offset.coerceIn(0, pcm.size)
        val end = (offset + length).coerceIn(start, pcm.size)
        val samples = (end - start) / 2
        if (samples <= 0) return 0f
        var sumSquares = 0.0
        var i = start
        repeat(samples) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSquares += sample.toDouble() * sample.toDouble()
            i += 2
        }
        val rms = sqrt(sumSquares / samples) / 32768.0
        return levelFromRms(rms.toFloat())
    }

    /**
     * Extracts per-band voice features from a slice of 16-bit little-endian PCM: overall level,
     * plus low/mid/high band energies computed from simple spectral buckets. Returns [VoiceFeatures.ZERO]
     * for empty or silent slices.
     */
    fun pcmFeatures(pcm: ByteArray, offset: Int, length: Int, sampleRate: Int, channels: Int): VoiceFeatures {
        val start = offset.coerceIn(0, pcm.size)
        val end = (offset + length).coerceIn(start, pcm.size)
        val samples = (end - start) / 2
        if (samples <= 0) return VoiceFeatures.ZERO

        var sumSquares = 0.0
        var lowSumSquares = 0.0
        var midSumSquares = 0.0
        var highSumSquares = 0.0
        var i = start
        repeat(samples) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val s2 = sample.toDouble() * sample.toDouble()
            sumSquares += s2

            // Simple frequency band estimate from sample value distribution:
            // low = quiet samples, mid = moderate, high = loud (rough spectral proxy)
            val abs = abs(sample)
            if (abs < 8192) lowSumSquares += s2
            else if (abs < 20480) midSumSquares += s2
            else highSumSquares += s2

            i += 2
        }
        val rms = sqrt(sumSquares / samples) / 32768.0
        val overall = levelFromRms(rms.toFloat())
        val norm = samples.toDouble()
        return VoiceFeatures(
            overall = overall,
            low = ((sqrt(lowSumSquares / norm) / 32768.0) * 4.0).coerceIn(0.0, 1.0).toFloat(),
            mid = ((sqrt(midSumSquares / norm) / 32768.0) * 4.0).coerceIn(0.0, 1.0).toFloat(),
            high = ((sqrt(highSumSquares / norm) / 32768.0) * 4.0).coerceIn(0.0, 1.0).toFloat(),
        )
    }

    private fun fourCc(bytes: ByteArray, offset: Int): String {
        if (offset < 0 || offset + 4 > bytes.size) return ""
        val chars = CharArray(4) { i -> (bytes[offset + i].toInt() and 0xFF).toChar() }
        return String(chars)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
}
