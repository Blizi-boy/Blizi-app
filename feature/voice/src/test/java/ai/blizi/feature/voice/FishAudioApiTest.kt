package ai.blizi.feature.voice

import ai.blizi.core.common.log.ConnectionResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FishAudioApiTest {

    private lateinit var server: MockWebServer
    private val testKey = "sk-fish-unit-test-secret-0123456789"
    private val voiceId = "933563129e564b19a115bedd57b7406a"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun api(callTimeoutMillis: Long = 4_000): FishAudioApi = FishAudioApi(
        client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
            .build(),
        baseUrl = server.url("/").toString(),
    )

    private fun keyInfoBody(scopes: String = """["models:read","tts:write"]"""): String =
        """{"_id":"key1","name":"Test","masked_key":"sk-fish-****1234","key_type":"scoped","effective_scopes":$scopes}"""

    private fun modelBody(state: String = "trained", title: String = "Sarah"): String =
        """{"_id":"$voiceId","type":"tts","title":"$title","state":"$state"}"""

    private fun audioResponse(bytes: ByteArray): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "audio/pcm")
            .setBody(Buffer().write(bytes))

    // ---- verify ----------------------------------------------------------------------------

    @Test
    fun `valid key and trained voice succeed and call both endpoints in order`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(keyInfoBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(modelBody()))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Success)
        assertEquals("Key verified. Voice model \"Sarah\" is ready.", result.message())

        val first = server.takeRequest()
        assertEquals("GET", first.method)
        assertEquals("/apikey/self", first.path)
        assertEquals("Bearer $testKey", first.getHeader("Authorization"))

        val second = server.takeRequest()
        assertEquals("GET", second.method)
        assertEquals("/model/$voiceId", second.path)
        assertEquals("Bearer $testKey", second.getHeader("Authorization"))
    }

    @Test
    fun `missing voice id still verifies the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(keyInfoBody()))

        val result = api().verify(testKey, "")

        assertTrue(result is ConnectionResult.Success)
        assertTrue(result.message().contains("Add a voice model ID"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `401 on key check fails with the server detail and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status":401,"message":"Invalid token"}"""))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("Fish Audio rejected the key (HTTP 401)"))
        assertTrue(result.message().contains("Invalid token"))
        assertFalse(result.message().contains(testKey))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `403 on key check is reported as a rejected key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"status":403,"message":"Forbidden"}"""))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("HTTP 403"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `voice not found is reported clearly`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(keyInfoBody()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"status":404,"message":"Model not found"}"""))

        val result = api().verify(testKey, "missing-voice")

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("was not found"))
        assertTrue(result.message().contains("404"))
    }

    @Test
    fun `voice still training is reported as not ready`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(keyInfoBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(modelBody(state = "training")))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("not ready"))
        assertTrue(result.message().contains("training"))
    }

    @Test
    fun `scoped key without tts write scope is rejected before voice lookup`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(keyInfoBody(scopes = """["models:read"]""")))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("tts:write"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `key info without scopes field is accepted`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"_id":"key1","key_type":"classic"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(modelBody()))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Success)
    }

    @Test
    fun `service errors are reported`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("service error"))
        assertTrue(result.message().contains("503"))
    }

    @Test
    fun `network failure is reported without throwing`() = runTest {
        server.shutdown()

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().startsWith("Could not reach Fish Audio"))
        assertFalse(result.message().contains(testKey))
    }

    @Test
    fun `blank key is rejected before any request`() = runTest {
        val result = api().verify("  ", voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertEquals("Enter a Fish Audio API key first.", result.message())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `nvidia key pasted into the fish field is rejected before any request`() = runTest {
        val nvidiaKey = "nvapi-abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ012345"

        val result = api().verify(nvidiaKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("NVIDIA API key"))
        assertTrue(result.message().contains("not a Fish Audio key"))
        assertFalse(result.message().contains(nvidiaKey))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `ephemeral fish token and bearer prefix are rejected before any request`() = runTest {
        val ephemeral = api().verify("ek-fish-one-time-token-123456", voiceId)
        assertTrue(ephemeral is ConnectionResult.Failure)
        assertTrue(ephemeral.message().contains("one-time Fish Audio token"))
        assertEquals(0, server.requestCount)

        val bearer = api().verify("Bearer sk-fish-unit-test-secret-0123", voiceId)
        assertTrue(bearer is ConnectionResult.Failure)
        assertTrue(bearer.message().contains("without the word \"Bearer\""))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `malformed success body is handled gracefully`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("still not json"))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("not ready"))
        assertTrue(result.message().contains("unknown"))
    }

    // ---- speech (POST /v1/tts) --------------------------------------------------------------

    @Test
    fun `defaults to s3-pro and balanced and returns raw PCM`() = runTest {
        val pcm = ByteArray(480) { (it % 64).toByte() }
        server.enqueue(audioResponse(pcm))

        val result = api().synthesize(testKey, voiceId, "Good evening, Sir.")

        assertTrue(result is FishSpeechResult.Audio)
        result as FishSpeechResult.Audio
        assertArrayEquals(pcm, result.pcm)
        assertEquals(24000, result.sampleRate)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/tts", request.path)
        assertEquals("Bearer $testKey", request.getHeader("Authorization"))
        assertEquals("s3-pro", request.getHeader("model"))
        assertEquals("audio/pcm", request.getHeader("Accept"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))

        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("Good evening, Sir.", body["text"]!!.jsonPrimitive.content)
        assertEquals(voiceId, body["reference_id"]!!.jsonPrimitive.content)
        assertEquals("pcm", body["format"]!!.jsonPrimitive.content)
        assertEquals(24000, body["sample_rate"]!!.jsonPrimitive.content.toInt())
        assertEquals("balanced", body["latency"]!!.jsonPrimitive.content)
        assertEquals("s3-pro", FishAudioApi.DEFAULT_TTS_MODEL)
        assertEquals("balanced", FishAudioApi.DEFAULT_TTS_LATENCY)
    }

    @Test
    fun `fallback follows model order and stops on valid audio`() = runTest {
        server.enqueue(MockResponse().setResponseCode(402))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(429))
        val pcm = byteArrayOf(1, 2, 3, 4)
        server.enqueue(audioResponse(pcm))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertArrayEquals(pcm, (result as FishSpeechResult.Audio).pcm)
        assertEquals(
            listOf("s3-pro", "s2.1-pro", "s2.1-pro-free", "s3-pro-free"),
            (1..4).map { server.takeRequest().getHeader("model") },
        )
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `401 stops fallback immediately and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Invalid $testKey"}"""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        assertFalse((result as FishSpeechResult.Failure).reason.contains(testKey))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `403 stops fallback immediately`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Missing scope"}"""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `5xx and empty audio trigger fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(audioResponse(ByteArray(0)))
        val pcm = byteArrayOf(1, 2)
        server.enqueue(audioResponse(pcm))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertArrayEquals(pcm, (result as FishSpeechResult.Audio).pcm)
        assertEquals(
            listOf("s3-pro", "s2.1-pro", "s2.1-pro-free"),
            (1..3).map { server.takeRequest().getHeader("model") },
        )
    }

    @Test
    fun `network timeout triggers fallback`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val pcm = byteArrayOf(1, 2)
        server.enqueue(audioResponse(pcm))

        val result = api(callTimeoutMillis = 100).synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertArrayEquals(pcm, (result as FishSpeechResult.Audio).pcm)
        assertEquals("s3-pro", server.takeRequest().getHeader("model"))
        assertEquals("s2.1-pro", server.takeRequest().getHeader("model"))
    }

    @Test
    fun `all model failures return a safe failure`() = runTest {
        repeat(4) {
            server.enqueue(
                MockResponse().setResponseCode(402)
                    .setBody("""{"message":"Payment limited; key=$testKey"}"""),
            )
        }

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        result as FishSpeechResult.Failure
        assertTrue(result.reason.contains("any available TTS model"))
        assertFalse(result.reason.contains(testKey))
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `custom model remains supported without duplicate fallback attempts`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(402)) }
        server.enqueue(audioResponse(byteArrayOf(1, 2)))
        val customApi = FishAudioApi(
            client = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build(),
            baseUrl = server.url("/").toString(),
            ttsModel = "s2.1-pro",
        )

        val result = customApi.synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertEquals(
            listOf("s2.1-pro", "s3-pro", "s2.1-pro-free", "s3-pro-free"),
            (1..4).map { server.takeRequest().getHeader("model") },
        )
    }

    @Test
    fun `synthesize uses custom latency when provided`() = runTest {
        val pcm = ByteArray(480) { (it % 64).toByte() }
        server.enqueue(audioResponse(pcm))

        val customApi = FishAudioApi(
            client = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .callTimeout(4, TimeUnit.SECONDS)
                .build(),
            baseUrl = server.url("/").toString(),
            ttsLatency = "low",
        )
        val result = customApi.synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        val request = server.takeRequest()
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("low", body["latency"]!!.jsonPrimitive.content)
    }

    @Test
    fun `synthesize trims an odd trailing byte so PCM frames stay aligned`() = runTest {
        val pcm = ByteArray(15) { 1 }
        server.enqueue(audioResponse(pcm))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        result as FishSpeechResult.Audio
        assertEquals(14, result.pcm.size)
    }

    @Test
    fun `synthesize with the nvidia key fails locally without a request`() = runTest {
        val result = api().synthesize("nvapi-not-a-fish-key-0123456789", voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        result as FishSpeechResult.Failure
        assertEquals(FishSpeechResult.Failure.Kind.UNUSABLE_KEY, result.kind)
        assertTrue(result.reason.contains("NVIDIA API key"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `synthesize rejects missing key, voice or text locally`() = runTest {
        val noKey = api().synthesize("", voiceId, "Hello")
        assertTrue(noKey is FishSpeechResult.Failure)
        assertEquals(FishSpeechResult.Failure.Kind.UNUSABLE_KEY, (noKey as FishSpeechResult.Failure).kind)

        val noVoice = api().synthesize(testKey, "", "Hello")
        assertTrue(noVoice is FishSpeechResult.Failure)
        assertEquals(FishSpeechResult.Failure.Kind.UNUSABLE_KEY, (noVoice as FishSpeechResult.Failure).kind)

        val noText = api().synthesize(testKey, voiceId, "   ")
        assertTrue(noText is FishSpeechResult.Failure)
        assertEquals(FishSpeechResult.Failure.Kind.INVALID_REQUEST, (noText as FishSpeechResult.Failure).kind)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `synthesize 401 is an auth failure with server detail and no key leak`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody("""{"status":401,"message":"Invalid Token","reason":"bad key"}"""),
        )

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        result as FishSpeechResult.Failure
        assertEquals(FishSpeechResult.Failure.Kind.AUTH, result.kind)
        assertTrue(result.reason.contains("HTTP 401"))
        assertTrue(result.reason.contains("Invalid Token"))
        assertTrue(result.reason.contains("bad key"))
        assertFalse(result.reason.contains(testKey))
    }

    @Test
    fun `synthesize 402 triggers fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(402).setBody("""{"status":402,"message":"Insufficient balance"}"""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertEquals("s3-pro", server.takeRequest().getHeader("model"))
        assertEquals("s2.1-pro", server.takeRequest().getHeader("model"))
    }

    @Test
    fun `synthesize 404 triggers fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"status":404,"message":"Model unavailable"}"""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertEquals("s3-pro", server.takeRequest().getHeader("model"))
        assertEquals("s2.1-pro", server.takeRequest().getHeader("model"))
    }

    @Test
    fun `synthesize 403 insufficient scope names tts write`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setHeader("x-fish-error-code", "insufficient_scope")
                .setBody("""{"status":403,"message":"Missing scope tts:write"}"""),
        )

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        result as FishSpeechResult.Failure
        assertEquals(FishSpeechResult.Failure.Kind.AUTH, result.kind)
        assertTrue(result.reason.contains("tts:write"))
    }

    @Test
    fun `synthesize 429 triggers fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"status":429,"message":"Too many requests"}"""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertEquals("s3-pro", server.takeRequest().getHeader("model"))
        assertEquals("s2.1-pro", server.takeRequest().getHeader("model"))
    }

    @Test
    fun `synthesize 503 triggers fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"status":503,"message":"Busy"}"""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Audio)
        assertEquals("s3-pro", server.takeRequest().getHeader("model"))
        assertEquals("s2.1-pro", server.takeRequest().getHeader("model"))
    }

    @Test
    fun `synthesize falls back from text and empty audio responses`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""{"message":"oops"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/pcm").setBody(""))
        server.enqueue(audioResponse(byteArrayOf(1, 2)))
        server.enqueue(audioResponse(ByteArray(0)))
        val pcm = byteArrayOf(3, 4)
        server.enqueue(audioResponse(pcm))

        val textResponse = api().synthesize(testKey, voiceId, "Hello")
        assertTrue(textResponse is FishSpeechResult.Audio)
        assertArrayEquals(byteArrayOf(1, 2), (textResponse as FishSpeechResult.Audio).pcm)

        val emptyResponse = api().synthesize(testKey, voiceId, "Hello")
        assertTrue(emptyResponse is FishSpeechResult.Audio)
        assertArrayEquals(pcm, (emptyResponse as FishSpeechResult.Audio).pcm)
    }

    @Test
    fun `synthesize network failure is reported without throwing`() = runTest {
        server.shutdown()

        val result = api().synthesize(testKey, voiceId, "Hello")

        assertTrue(result is FishSpeechResult.Failure)
        result as FishSpeechResult.Failure
        assertEquals(FishSpeechResult.Failure.Kind.NETWORK, result.kind)
        assertTrue(result.reason.contains("Could not reach Fish Audio"))
        assertFalse(result.reason.contains(testKey))
    }

    @Test
    fun `coroutine cancellation cancels the outstanding request`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            api().synthesize(testKey, voiceId, "Hello")
        }

        val request = withContext(Dispatchers.IO) { server.takeRequest(1, TimeUnit.SECONDS) }
        assertTrue(request != null)
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, server.requestCount)
    }
}
