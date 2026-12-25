package ai.blizi.feature.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmAudioTest {

    /** Builds a small 16-bit PCM WAV, optionally with an extra chunk before `data`. */
    private fun wav(
        pcm: ByteArray,
        sampleRate: Int = 24000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
        formatTag: Int = 1,
        extraChunk: Boolean = false,
        declaredDataBytes: Int? = null,
    ): ByteArray {
        val extra = if (extraChunk) 8 + 24 else 0 // "LIST" chunk header (8 bytes) + 24 bytes of payload
        val dataSize = declaredDataBytes ?: pcm.size
        val total = 12 + 24 + extra + 8 + pcm.size
        val buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(total - 8)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        if (extraChunk) {
            buffer.put("LIST".toByteArray(Charsets.US_ASCII))
            buffer.putInt(24)
            buffer.put(ByteArray(24))
        }
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(formatTag.toShort())
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * channels * bitsPerSample / 8)
        buffer.putShort((channels * bitsPerSample / 8).toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        buffer.put(pcm)
        return buffer.array()
    }

    private fun pcmOf(vararg samples: Short): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it) }
        return buffer.array()
    }

    @Test
    fun `parses a standard 16-bit mono wav and skips extra chunks`() {
        val pcm = pcmOf(0, 1000, -1000, 2000)
        val bytes = wav(pcm, extraChunk = true)

        val format = PcmAudio.parseWav(bytes)

        assertNotNull(format)
        format!!
        assertEquals(24000, format.sampleRate)
        assertEquals(1, format.channels)
        assertEquals(16, format.bitsPerSample)
        assertEquals(pcm.size, format.dataSize)
        assertEquals(bytes.size - pcm.size, format.dataOffset)
    }

    @Test
    fun `wav to clip copies exactly the pcm data for mono and stereo`() {
        val mono = PcmAudio.wavToClip(wav(pcmOf(10, -10, 20, -20)))
        assertNotNull(mono)
        assertEquals(1, mono!!.channels)
        assertEquals(4, mono.frames)
        assertEquals(24000, mono.sampleRate)
        assertTrue(mono.durationMs() in 0..1)

        val stereoPcm = pcmOf(1, 2, 3, 4, 5, 6)
        val stereo = PcmAudio.wavToClip(wav(stereoPcm, channels = 2))
        assertNotNull(stereo)
        assertEquals(2, stereo!!.channels)
        assertEquals(3, stereo.frames)
        assertEquals(12, stereo.pcm.size)
    }

    @Test
    fun `rejects non-riff, non-pcm and non-16-bit wav data`() {
        assertNull(PcmAudio.parseWav(ByteArray(0)))
        assertNull(PcmAudio.parseWav("RIFF....AVI ".toByteArray(Charsets.US_ASCII)))
        assertNull(PcmAudio.wavToClip(wav(pcmOf(1, 2), formatTag = 3))) // IEEE float
        assertNull(PcmAudio.wavToClip(wav(pcmOf(1, 2), bitsPerSample = 8)))
        assertNull(PcmAudio.wavToClip(wav(pcmOf(1, 2), channels = 3)))
        assertNull(PcmAudio.wavToClip(wav(pcmOf(1, 2), sampleRate = 200)))
    }

    @Test
    fun `wav with a placeholder data size is clamped to the bytes actually present`() {
        // Fish documents WAV responses with a placeholder RIFF/data size; only the byte count
        // can be trusted, so the parser clamps the declared size to what is available.
        val clip = PcmAudio.wavToClip(ByteArray(0).let { wav(pcmOf(100, 200, 300, 400), declaredDataBytes = -16) })

        assertNotNull(clip)
        assertEquals(8, clip!!.pcm.size)
        assertEquals(4, clip.frames)
    }

    @Test
    fun `level from rms maps the documented decibel range`() {
        assertEquals(0f, PcmAudio.levelFromRms(0f), 0f)
        assertEquals(0f, PcmAudio.levelFromRms(-1f), 0f)
        assertEquals(0f, PcmAudio.levelFromRms(Float.NaN), 0f)
        assertEquals(1f, PcmAudio.levelFromRms(1f), 0.0001f)
        // 0.01 normalized RMS is -40 dBFS: 10 dB above the -50 dB floor -> 0.25.
        assertEquals(0.25f, PcmAudio.levelFromRms(0.01f), 0.0005f)
        // Anything below -50 dBFS is silence.
        assertEquals(0f, PcmAudio.levelFromRms(0.001f), 0f)
    }

    @Test
    fun `pcm level measures silence and full-scale square waves`() {
        val silence = ByteArray(200)
        assertEquals(0f, PcmAudio.pcmLevel(silence, 0, silence.size), 0f)

        val full = pcmOf(*ShortArray(20) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE })
        assertEquals(1f, PcmAudio.pcmLevel(full, 0, full.size), 0.01f)

        // Half-scale square wave is about -6 dBFS -> (44/40) clamped to 1.0; quarter-scale is
        // about -12 dBFS -> 0.95. A quiet signal at -26 dBFS lands near 0.6.
        val quiet = pcmOf(*ShortArray(20) { 1638 }) // 1638/32768 = 0.05 -> -26 dBFS
        assertEquals(0.6f, PcmAudio.pcmLevel(quiet, 0, quiet.size), 0.01f)
    }

    @Test
    fun `pcm level rounds down to whole samples and clamps offsets`() {
        val pcm = pcmOf(Short.MAX_VALUE, Short.MAX_VALUE, Short.MAX_VALUE)

        assertEquals(0f, PcmAudio.pcmLevel(pcm, 0, 1), 0f) // a lone byte is not a sample
        assertEquals(1f, PcmAudio.pcmLevel(pcm, 2, 100), 0.01f) // overlong length is clamped
        assertEquals(0f, PcmAudio.pcmLevel(pcm, 999, 10), 0f) // past the end
        assertEquals(0f, PcmAudio.pcmLevel(pcm, -4, 4), 0f) // negative offset clamps to nothing
    }
}
