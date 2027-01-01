package ai.blizi.feature.brain

import ai.blizi.feature.tools.ToolCall
import ai.blizi.feature.tools.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class NvidiaApiChatTest {

    private lateinit var server: MockWebServer
    private val testKey = "nvapi-chat-unit-secret-9876543210"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun api(readTimeoutSeconds: Long = 2): NvidiaApi = NvidiaApi(
        client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(readTimeoutSeconds + 2, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build(),
        baseUrl = server.url("/v1").toString(),
        testModel = "test/verify-model",
        chatModel = "test/chat-model",
    )

    private fun completion(content: String): String =
        """{"id":"cmpl-1","choices":[{"index":0,"message":{"role":"assistant","content":"$content"}}]}"""

    @Test
    fun `success sends system prompt then turns in order and trims the reply`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion("  Good evening, Sir.  ")))

        val outcome = api().chat(
            apiKey = testKey,
            systemPrompt = "SYSTEM PROMPT",
            turns = listOf(
                ChatTurn(ChatRole.USER, "Hello"),
                ChatTurn(ChatRole.ASSISTANT, "Good evening."),
                ChatTurn(ChatRole.USER, "How are you?"),
            ),
            model = "test/chat-model",
        )

        assertTrue(outcome is NvidiaChatOutcome.Success)
        assertEquals("Good evening, Sir.", (outcome as NvidiaChatOutcome.Success).text)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer $testKey", recorded.getHeader("Authorization"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"test/chat-model\""))
        assertTrue(body.contains("\"stream\":false"))
        assertTrue(body.contains("\"temperature\":0.6"))
        assertTrue(body.contains("\"max_tokens\":400"))
        assertTrue(body.contains("""{"role":"system","content":"SYSTEM PROMPT"}"""))
        assertTrue(body.contains("""{"role":"user","content":"Hello"}"""))
        assertTrue(body.contains("""{"role":"assistant","content":"Good evening."}"""))
        assertTrue(body.contains("""{"role":"user","content":"How are you?"}"""))
        // Order matters: system, then the turns oldest -> newest.
        val order = listOf("SYSTEM PROMPT", "Hello", "Good evening.", "How are you?").map { body.indexOf(it) }
        assertEquals(order.sorted(), order)
    }

    @Test
    fun `reasoning model is asked to turn thinking off`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion("Hello, Sir!")))

        val outcome = api().chat(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(ChatTurn(ChatRole.USER, "Hi")),
            model = NvidiaApi.DEFAULT_CHAT_MODEL,
        )

        assertTrue(outcome is NvidiaChatOutcome.Success)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"model\":\"${NvidiaApi.DEFAULT_CHAT_MODEL}\""))
        assertTrue(body.contains("\"chat_template_kwargs\":{\"enable_thinking\":false}"))
    }

    @Test
    fun `non-reasoning model request has no thinking override`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion("Hello!")))

        val outcome = api().chat(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(ChatTurn(ChatRole.USER, "Hi")),
            model = NvidiaApi.DEFAULT_FALLBACK_MODEL,
        )

        assertTrue(outcome is NvidiaChatOutcome.Success)
        val body = server.takeRequest().body.readUtf8()
        assertFalse(body.contains("chat_template_kwargs"))
        assertFalse(body.contains("enable_thinking"))
    }

    @Test
    fun `blank content is reported as an empty reply`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion("   \n ")))

        val outcome = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))

        assertTrue(outcome is NvidiaChatOutcome.Failure)
        val failure = outcome as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY, failure.kind)
        assertTrue(failure.reason.contains("empty"))
        assertFalse(failure.reason.contains(testKey))
    }

    @Test
    fun `blank content, empty choices and null content are empty replies`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cmpl-1","choices":[]}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"role":"assistant","content":null}}]}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"role":"assistant","content":""}}]}"""),
        )

        repeat(3) { index ->
            val outcome = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))
            assertTrue("case $index", outcome is NvidiaChatOutcome.Failure)
            val failure = outcome as NvidiaChatOutcome.Failure
            assertEquals("case $index", NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY, failure.kind)
            assertTrue(failure.reason.contains("empty"))
        }
    }

    @Test
    fun `malformed json and unexpected shapes are unreadable replies`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>not json</html>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cmpl-1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":"not-an-array"}"""))

        repeat(3) { index ->
            val outcome = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))
            assertTrue("case $index", outcome is NvidiaChatOutcome.Failure)
            val failure = outcome as NvidiaChatOutcome.Failure
            assertEquals("case $index", NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY, failure.kind)
            assertTrue(failure.reason.contains("could not read"))
        }
    }

    @Test
    fun `401 and 403 are auth failures and never leak the key`() = runTest {
        for (code in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("""{"status":$code}"""))

            val outcome = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))

            assertTrue(outcome is NvidiaChatOutcome.Failure)
            val failure = outcome as NvidiaChatOutcome.Failure
            assertEquals(NvidiaChatOutcome.Failure.Kind.AUTH, failure.kind)
            assertTrue(failure.reason.contains("rejected"))
            assertTrue(failure.reason.contains("HTTP $code"))
            assertFalse(failure.reason.contains(testKey))
        }
    }

    @Test
    fun `404 and 410 mean the model is unavailable`() = runTest {
        for (code in listOf(404, 410)) {
            server.enqueue(MockResponse().setResponseCode(code))

            val outcome = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")), model = "test/gone")

            val failure = outcome as NvidiaChatOutcome.Failure
            assertEquals(NvidiaChatOutcome.Failure.Kind.MODEL_UNAVAILABLE, failure.kind)
            assertTrue(failure.reason.contains("test/gone"))
            assertTrue(failure.reason.contains("HTTP $code"))
        }
    }

    @Test
    fun `429 and 503 are distinct service failures`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(503))

        val limited = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi"))) as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.RATE_LIMITED, limited.kind)
        assertTrue(limited.reason.contains("429"))

        val service = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi"))) as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.SERVICE, service.kind)
        assertTrue(service.reason.contains("503"))
    }

    @Test
    fun `timeout is a friendly network failure and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val outcome = api(readTimeoutSeconds = 1).chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))

        assertTrue(outcome is NvidiaChatOutcome.Failure)
        val failure = outcome as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.NETWORK, failure.kind)
        assertTrue(failure.reason.contains("took too long"))
        assertFalse(failure.reason.contains(testKey))
    }

    @Test
    fun `unreachable server is reported without throwing`() = runTest {
        server.shutdown()

        val outcome = api().chat(testKey, "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))

        assertTrue(outcome is NvidiaChatOutcome.Failure)
        val failure = outcome as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.NETWORK, failure.kind)
        assertFalse(failure.reason.contains(testKey))
    }

    @Test
    fun `blank key is rejected before any request`() = runTest {
        val outcome = api().chat("   ", "SYSTEM", listOf(ChatTurn(ChatRole.USER, "Hi")))

        assertTrue(outcome is NvidiaChatOutcome.Failure)
        val failure = outcome as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.AUTH, failure.kind)
        assertTrue(failure.reason.contains("No NVIDIA API key"))
        assertEquals(0, server.requestCount)
    }

    // ---- chatWithTools request/response format ----------------------------------------------

    private fun toolSpec() = ToolSpec(
        name = "phone_action",
        description = "Performs actions on the phone",
        parameters = buildJsonObject { put("type", "object") },
    )

    @Test
    fun `chatWithTools advertises the tool schema and parses returned tool calls`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call-1","type":"function","function":{"name":"phone_action","arguments":"{\"action\":\"tap\"}"}}]}}]}""",
            ),
        )

        val outcome = api().chatWithTools(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(ChatTurn(ChatRole.USER, "Tap it")),
            tools = listOf(toolSpec()),
            model = "test/chat-model",
        )

        assertTrue(outcome is NvidiaChatOutcome.ToolCalls)
        val call = (outcome as NvidiaChatOutcome.ToolCalls).calls.single()
        assertEquals("call-1", call.id)
        assertEquals("phone_action", call.name)
        assertEquals("""{"action":"tap"}""", call.arguments)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"model\":\"test/chat-model\""))
        assertTrue(body.contains("\"tool_choice\":\"auto\""))
        assertTrue(
            body.contains(
                "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"phone_action\"," +
                    "\"description\":\"Performs actions on the phone\",\"parameters\":{\"type\":\"object\"}}}]",
            ),
        )
    }

    @Test
    fun `chatWithTools omits tools and tool choice when no tools are enabled`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion("Hello, Sir.")))

        val outcome = api().chatWithTools(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(ChatTurn(ChatRole.USER, "Hi")),
            tools = emptyList(),
        )

        assertTrue(outcome is NvidiaChatOutcome.Success)
        assertEquals("Hello, Sir.", (outcome as NvidiaChatOutcome.Success).text)
        val body = server.takeRequest().body.readUtf8()
        assertFalse(body.contains("\"tools\""))
        assertFalse(body.contains("\"tool_choice\""))
    }

    @Test
    fun `chatWithTools sends assistant tool calls and tool results back`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion("Done.")))

        val outcome = api().chatWithTools(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(
                ChatTurn(ChatRole.USER, "Tap it"),
                ChatTurn(ChatRole.ASSISTANT, "", toolCalls = listOf(ToolCall("call-1", "phone_action", "{}"))),
                ChatTurn(ChatRole.TOOL, "Tapped.", toolCallId = "call-1"),
            ),
            tools = listOf(toolSpec()),
        )

        assertTrue(outcome is NvidiaChatOutcome.Success)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(
            body.contains(
                """{"role":"assistant","content":"","tool_calls":[{"id":"call-1","type":"function","function":{"name":"phone_action","arguments":"{}"}}]}""",
            ),
        )
        assertTrue(body.contains("""{"role":"tool","content":"Tapped.","tool_call_id":"call-1"}"""))
    }

    @Test
    fun `chatWithTools reports only malformed tool calls as an unreadable reply`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call-1","type":"function","function":{}},{"id":"call-2"}]}}]}""",
            ),
        )

        val outcome = api().chatWithTools(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(ChatTurn(ChatRole.USER, "Hi")),
            tools = listOf(toolSpec()),
        )

        assertTrue(outcome is NvidiaChatOutcome.Failure)
        val failure = outcome as NvidiaChatOutcome.Failure
        assertEquals(NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY, failure.kind)
        assertTrue(failure.reason.contains("tool request"))
        assertFalse(failure.reason.contains(testKey))
    }

    @Test
    fun `chatWithTools accepts object arguments and a missing call id`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"type":"function","function":{"name":"phone_action","arguments":{"action":"tap"}}}]}}]}""",
            ),
        )

        val outcome = api().chatWithTools(
            apiKey = testKey,
            systemPrompt = "SYSTEM",
            turns = listOf(ChatTurn(ChatRole.USER, "Tap")),
            tools = listOf(toolSpec()),
        )

        assertTrue(outcome is NvidiaChatOutcome.ToolCalls)
        val call = (outcome as NvidiaChatOutcome.ToolCalls).calls.single()
        assertEquals("call_blizi_1", call.id)
        assertEquals("phone_action", call.name)
        assertEquals("""{"action":"tap"}""", call.arguments)
    }
}
