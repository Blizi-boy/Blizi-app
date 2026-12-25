package ai.blizi.feature.voice

import ai.blizi.core.common.log.ConnectionResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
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

    private fun api(): FishAudioApi = FishAudioApi(
        client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build(),
        baseUrl = server.url("/").toString(),
    )

    private fun keyInfoBody(scopes: String = """["models:read","tts:write"]"""): String =
        """{"_id":"key1","name":"Test","masked_key":"sk-fish-****1234","key_type":"scoped","effective_scopes":$scopes}"""

    private fun modelBody(state: String = "trained", title: String = "Sarah"): String =
        """{"_id":"$voiceId","type":"tts","title":"$title","state":"$state"}"""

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
    fun `401 on key check fails and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status":401,"message":"Invalid token"}"""))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("Key rejected (HTTP 401)"))
        assertFalse(result.message().contains(testKey))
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
    fun `malformed success body is handled gracefully`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("still not json"))

        val result = api().verify(testKey, voiceId)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("not ready"))
        assertTrue(result.message().contains("unknown"))
    }
}
