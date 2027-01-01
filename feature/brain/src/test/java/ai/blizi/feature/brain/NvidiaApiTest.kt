package ai.blizi.feature.brain

import ai.blizi.core.common.log.ConnectionResult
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
import java.util.concurrent.TimeUnit

class NvidiaApiTest {

    private lateinit var server: MockWebServer
    private val testKey = "nvapi-unit-test-secret-0123456789"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun api(): NvidiaApi = NvidiaApi(
        client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build(),
        baseUrl = server.url("/v1").toString(),
        testModel = "test/flash-model",
    )

    @Test
    fun `success on 200 sends bearer auth and expected request`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cmpl-1","choices":[]}"""))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Success)
        assertEquals("Connected. test/flash-model responded.", result.message())
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer $testKey", recorded.getHeader("Authorization"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"test/flash-model\""))
        assertTrue(body.contains("\"max_tokens\":4"))
        assertTrue(body.contains("\"stream\":false"))
    }

    @Test
    fun `verification of the default test model also turns thinking off`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cmpl-1","choices":[]}"""))

        val result = NvidiaApi(
            client = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .callTimeout(4, TimeUnit.SECONDS)
                .build(),
            baseUrl = server.url("/v1").toString(),
        ).verifyKey(testKey)

        assertTrue(result is ConnectionResult.Success)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"model\":\"${NvidiaApi.DEFAULT_TEST_MODEL}\""))
        assertTrue(body.contains("\"chat_template_kwargs\":{\"enable_thinking\":false}"))
    }

    @Test
    fun `401 is reported as rejected key and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status":401,"title":"Unauthorized"}"""))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("Key rejected"))
        assertTrue(result.message().contains("401"))
        assertFalse(result.message().contains(testKey))
    }

    @Test
    fun `403 is reported as rejected key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"status":403,"title":"Forbidden"}"""))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("Key rejected (HTTP 403)"))
    }

    @Test
    fun `404 mentions the test model`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("test/flash-model"))
        assertTrue(result.message().contains("404"))
    }

    @Test
    fun `410 reports retired model`() = runTest {
        server.enqueue(MockResponse().setResponseCode(410))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("retired"))
    }

    @Test
    fun `429 reports rate limit`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("rate limit"))
    }

    @Test
    fun `5xx reports service error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().contains("service error"))
        assertTrue(result.message().contains("503"))
    }

    @Test
    fun `network failure is reported without throwing`() = runTest {
        server.shutdown()

        val result = api().verifyKey(testKey)

        assertTrue(result is ConnectionResult.Failure)
        assertTrue(result.message().startsWith("Could not reach NVIDIA"))
        assertFalse(result.message().contains(testKey))
    }

    @Test
    fun `blank key is rejected before any request`() = runTest {
        val result = api().verifyKey("   ")

        assertTrue(result is ConnectionResult.Failure)
        assertEquals("Enter an NVIDIA API key first.", result.message())
        assertEquals(0, server.requestCount)
    }
}
