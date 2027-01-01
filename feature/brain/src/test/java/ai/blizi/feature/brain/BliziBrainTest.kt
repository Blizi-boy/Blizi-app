package ai.blizi.feature.brain

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.common.settings.ToolSettings
import ai.blizi.feature.tools.Tool
import ai.blizi.feature.tools.ToolContext
import ai.blizi.feature.tools.ToolOutcome
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.ToolSpec
import java.time.LocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

class BliziBrainTest {

    private lateinit var server: MockWebServer
    private val testKey = "nvapi-brain-unit-secret-1234567890"
    private val evening = LocalDateTime.of(2026, 12, 25, 21, 5)
    private val question = listOf(ChatTurn(ChatRole.USER, "What can you do?"))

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
            .retryOnConnectionFailure(false)
            .build(),
        baseUrl = server.url("/v1").toString(),
        testModel = "test/primary",
        chatModel = "test/primary",
    )

    private fun brain(): BliziBrain = BliziBrain(
        api = api(),
        primaryModel = "test/primary",
        fallbackModel = "test/fallback",
    )

    private fun completion(content: String): String =
        """{"choices":[{"message":{"role":"assistant","content":"$content"}}]}"""

    private suspend fun BliziBrain.ask(turns: List<ChatTurn> = question, key: String? = testKey): ChatResult =
        reply(apiKey = key, addressName = "Captain", now = evening, conversation = turns)

    private fun chat(model: String, content: String) =
        MockResponse().setResponseCode(200).setBody(
            """{"model":"$model","choices":[{"message":{"role":"assistant","content":"$content"}}]}""",
        )

    private fun toolCall(id: String, name: String, arguments: String = "{}"): MockResponse {
        val escaped = arguments.replace("\\", "\\\\").replace("\"", "\\\"")
        return MockResponse().setResponseCode(200).setBody(
            """{"model":"test/primary","choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"$id","type":"function","function":{"name":"$name","arguments":"$escaped"}}]}}]}""",
        )
    }

    @Test
    fun `primary success sends the personality prompt and conversation once`() = runTest {
        server.enqueue(chat("test/primary", "I can hold a conversation for now, Captain."))

        val result = brain().ask()

        assertTrue(result is ChatResult.Reply)
        val reply = result as ChatResult.Reply
        assertEquals("I can hold a conversation for now, Captain.", reply.text)
        assertEquals("test/primary", reply.model)
        assertFalse(reply.usedFallback)
        assertEquals(1, server.requestCount)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"model\":\"test/primary\""))
        assertTrue(body.contains("You are Blizi"))
        assertTrue(body.contains("\\\"Captain\\\""))
        assertTrue(body.contains("Friday 25 December 2026, 21:05"))
        assertTrue(body.contains("What can you do?"))
    }

    @Test
    fun `empty reply is retried once with the primary model`() = runTest {
        server.enqueue(chat("test/primary", " "))
        server.enqueue(chat("test/primary", "A useful answer, Captain."))

        val result = brain().ask()

        val reply = result as ChatResult.Reply
        assertEquals("A useful answer, Captain.", reply.text)
        assertEquals("test/primary", reply.model)
        assertFalse(reply.usedFallback)
        assertEquals(2, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/primary\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/primary\""))
    }

    @Test
    fun `a second empty reply falls back to the secondary model`() = runTest {
        server.enqueue(chat("test/primary", ""))
        server.enqueue(chat("test/primary", ""))
        server.enqueue(chat("test/fallback", "Salvaged by the second model."))

        val result = brain().ask()

        val reply = result as ChatResult.Reply
        assertEquals("Salvaged by the second model.", reply.text)
        assertEquals("test/fallback", reply.model)
        assertTrue(reply.usedFallback)
        assertEquals(3, server.requestCount)
        repeat(2) { assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/primary\"")) }
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/fallback\""))
    }

    @Test
    fun `network error on primary model falls back to secondary`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(chat("test/fallback", "Network recovered."))

        val result = brain().ask()

        val reply = result as ChatResult.Reply
        assertEquals("Network recovered.", reply.text)
        assertEquals("test/fallback", reply.model)
        assertTrue(reply.usedFallback)
        assertEquals(2, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/primary\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/fallback\""))
    }

    @Test
    fun `unreadable primary reply is retried then falls back`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[]}"""))
        server.enqueue(chat("test/fallback", "Readable again."))

        val result = brain().ask()

        val reply = result as ChatResult.Reply
        assertEquals("Readable again.", reply.text)
        assertTrue(reply.usedFallback)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `unavailable primary model goes straight to the fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(chat("test/fallback", "Fallback is available."))

        val result = brain().ask()

        val reply = result as ChatResult.Reply
        assertEquals("Fallback is available.", reply.text)
        assertEquals("test/fallback", reply.model)
        assertTrue(reply.usedFallback)
        assertEquals(2, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/primary\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"model\":\"test/fallback\""))
    }

    @Test
    fun `fallback failure is reported plainly and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[]}"""))
        server.enqueue(MockResponse().setResponseCode(503))

        val result = brain().ask()

        assertTrue(result is ChatResult.Failure)
        val failure = result as ChatResult.Failure
        assertTrue(failure.reason.contains("503"))
        assertFalse(failure.reason.contains(testKey))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `auth, rate limit and service errors are not retried or sent to the fallback`() = runTest {
        for (code in listOf(401, 403, 429, 500)) {
            server.enqueue(MockResponse().setResponseCode(code))

            val result = brain().ask()

            assertTrue("HTTP $code should fail", result is ChatResult.Failure)
            assertTrue((result as ChatResult.Failure).reason.contains("HTTP $code"))
            assertFalse(result.reason.contains(testKey))
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `missing key fails before any request`() = runTest {
        for (key in listOf(null, "", "   ")) {
            val result = brain().ask(key = key)
            assertTrue(result is ChatResult.Failure)
            assertTrue((result as ChatResult.Failure).reason.contains("No NVIDIA API key"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `blank conversation fails before any request`() = runTest {
        val result = brain().ask(turns = listOf(ChatTurn(ChatRole.USER, "   ")))
        assertTrue(result is ChatResult.Failure)
        assertTrue((result as ChatResult.Failure).reason.contains("nothing to send"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `prepareConversation drops blanks, orphan leading replies and anything after the last user turn`() {
        val orphaned = listOf(
            ChatTurn(ChatRole.ASSISTANT, "orphan greeting"),
            ChatTurn(ChatRole.USER, "first"),
            ChatTurn(ChatRole.ASSISTANT, "reply"),
        )
        // A reply with no following user turn is trimmed: the request must end on the user's turn.
        assertEquals(listOf(ChatTurn(ChatRole.USER, "first")), BliziBrain.prepareConversation(orphaned))
        val multiTurn = listOf(
            ChatTurn(ChatRole.USER, "first"),
            ChatTurn(ChatRole.ASSISTANT, "reply"),
            ChatTurn(ChatRole.USER, "second"),
        )
        assertEquals(multiTurn, BliziBrain.prepareConversation(multiTurn))
        val trailing = listOf(
            ChatTurn(ChatRole.USER, "first"),
            ChatTurn(ChatRole.USER, "   "),
            ChatTurn(ChatRole.ASSISTANT, "dangling reply"),
        )
        assertEquals(listOf(ChatTurn(ChatRole.USER, "first")), BliziBrain.prepareConversation(trailing))
        assertEquals(emptyList<ChatTurn>(), BliziBrain.prepareConversation(listOf(ChatTurn(ChatRole.ASSISTANT, "hi"))))
    }

    @Test
    fun `prepareConversation keeps the newest window starting on a user turn`() {
        val turns = (1..13).flatMap { n ->
            listOf(ChatTurn(ChatRole.USER, "U$n"), ChatTurn(ChatRole.ASSISTANT, "A$n"))
        }.dropLast(1) // 25 turns: U1, A1, ..., U13
        val prepared = BliziBrain.prepareConversation(turns)

        assertTrue(prepared.size <= BliziBrain.MAX_HISTORY_TURNS)
        assertEquals(ChatRole.USER, prepared.first().role)
        assertEquals(ChatRole.USER, prepared.last().role)
        assertEquals("U13", prepared.last().content)
        // Because the 20-turn window starts on an assistant turn, it is trimmed to the next user turn.
        assertEquals("U4", prepared.first().content)
        assertEquals(19, prepared.size)
    }

    @Test
    fun `phone tool results feed through multiple rounds when tools do not end the turn`() = runTest {
        val screenTool = TestTool("phone_screen", "Screen contents")
        val actionTool = TestTool("phone_action", "Action completed")
        val registry = ToolRegistry(listOf(screenTool, actionTool))
        val toolBrain = BliziBrain(
            api = api(),
            toolRegistry = registry,
            primaryModel = "test/primary",
            fallbackModel = "test/fallback",
        )
        server.enqueue(toolCall("screen-call", "phone_screen"))
        server.enqueue(toolCall("action-call", "phone_action"))
        server.enqueue(chat("test/primary", "I opened the requested screen, Captain."))

        val result = toolBrain.reply(
            apiKey = testKey,
            addressName = "Captain",
            now = evening,
            conversation = question,
        )

        assertTrue(result is ChatResult.Reply)
        assertEquals("I opened the requested screen, Captain.", (result as ChatResult.Reply).text)
        assertEquals(listOf("phone_screen", "phone_action"), listOf(screenTool.executions.single(), actionTool.executions.single()))
        assertEquals(3, server.requestCount)

        val firstRequest = server.takeRequest().body.readUtf8()
        assertTrue(firstRequest.contains("\"name\":\"phone_screen\""))
        val secondRequest = server.takeRequest().body.readUtf8()
        assertTrue(secondRequest.contains("\"tool_call_id\":\"screen-call\""))
        assertTrue(secondRequest.contains("Screen contents"))
        assertTrue(secondRequest.contains("\"name\":\"phone_action\""))
        val finalRequest = server.takeRequest().body.readUtf8()
        assertTrue(finalRequest.contains("\"tool_call_id\":\"screen-call\""))
        assertTrue(finalRequest.contains("\"tool_call_id\":\"action-call\""))
        assertTrue(finalRequest.contains("Screen contents"))
        assertTrue(finalRequest.contains("Action completed"))
    }

    @Test
    fun `explicit end turn tool returns its tool result without another model request`() = runTest {
        val finalTool = TestTool("phone_screen", "Screen contents", endsTurn = true)
        val toolBrain = BliziBrain(
            api = api(),
            toolRegistry = ToolRegistry(listOf(finalTool)),
            primaryModel = "test/primary",
            fallbackModel = "test/fallback",
        )
        server.enqueue(toolCall("screen-call", "phone_screen"))

        val result = toolBrain.reply(
            apiKey = testKey,
            addressName = "Captain",
            now = evening,
            conversation = question,
        )

        assertTrue(result is ChatResult.Reply)
        assertEquals("Screen contents", (result as ChatResult.Reply).text)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `more than five tool rounds still reach a final answer`() = runTest {
        val screenTool = TestTool("phone_screen", "Screen contents")
        val toolBrain = BliziBrain(
            api = api(),
            toolRegistry = ToolRegistry(listOf(screenTool)),
            primaryModel = "test/primary",
            fallbackModel = "test/fallback",
        )
        repeat(6) { index -> server.enqueue(toolCall("screen-$index", "phone_screen")) }
        server.enqueue(chat("test/primary", "Finished, Captain."))

        val result = toolBrain.reply(
            apiKey = testKey,
            addressName = "Captain",
            now = evening,
            conversation = question,
        )

        assertTrue(result is ChatResult.Reply)
        assertEquals("Finished, Captain.", (result as ChatResult.Reply).text)
        assertEquals(6, screenTool.executions.size)
        assertEquals(7, server.requestCount)
    }

    @Test
    fun `tool steps are logged with names and lengths only`() = runTest {
        val tool = TestTool("phone_action", "Sensitive screen text 12345")
        val log = RecordingLog()
        val toolBrain = BliziBrain(
            api = api(),
            toolRegistry = ToolRegistry(listOf(tool)),
            primaryModel = "test/primary",
            fallbackModel = "test/fallback",
        )
        server.enqueue(toolCall("call-1", "phone_action", """{"action":"tap"}"""))
        server.enqueue(chat("test/primary", "Done, Captain."))

        val result = toolBrain.reply(
            apiKey = testKey,
            addressName = "Captain",
            now = evening,
            conversation = question,
            log = log,
        )

        assertTrue(result is ChatResult.Reply)
        assertTrue(log.lines.any { it == "[I/Tools] Tool start: phone_action (args=16 chars)" })
        assertTrue(log.lines.any { it == "[I/Tools] Tool success: phone_action (result=27 chars)" })
        val all = log.lines.joinToString("\n")
        assertFalse(all.contains("Sensitive screen text"))
        assertFalse(all.contains("tap"))
        assertFalse(all.contains(testKey))
    }

    @Test
    fun `failed tool is logged as a warning without its error text`() = runTest {
        val failing = object : Tool {
            override val spec = ToolSpec("phone_action", "Test phone_action tool", buildJsonObject { put("type", "object") })

            override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome =
                ToolOutcome.error("Sensitive failure detail 12345")

            override suspend fun execute(
                arguments: JsonObject,
                settings: ToolSettings,
                context: ToolContext,
            ): ToolOutcome = execute(arguments, settings)
        }
        val log = RecordingLog()
        val toolBrain = BliziBrain(
            api = api(),
            toolRegistry = ToolRegistry(listOf(failing)),
            primaryModel = "test/primary",
            fallbackModel = "test/fallback",
        )
        server.enqueue(toolCall("call-1", "phone_action"))
        server.enqueue(chat("test/primary", "It failed, Captain."))

        val result = toolBrain.reply(
            apiKey = testKey,
            addressName = "Captain",
            now = evening,
            conversation = question,
            log = log,
        )

        assertTrue(result is ChatResult.Reply)
        assertTrue(log.lines.any { it.startsWith("[W/Tools] Tool failed: phone_action (error") })
        val all = log.lines.joinToString("\n")
        assertFalse(all.contains("Sensitive failure detail"))
        assertFalse(all.contains(testKey))
    }

    @Test
    fun `retry after a tool round keeps tool history and does not re-run the tool`() = runTest {
        val screenTool = TestTool("phone_screen", "Screen contents")
        val toolBrain = BliziBrain(
            api = api(),
            toolRegistry = ToolRegistry(listOf(screenTool)),
            primaryModel = "test/primary",
            fallbackModel = "test/fallback",
        )
        server.enqueue(toolCall("screen-call", "phone_screen"))
        server.enqueue(chat("test/primary", " "))
        server.enqueue(chat("test/primary", "Recovered, Captain."))

        val result = toolBrain.reply(
            apiKey = testKey,
            addressName = "Captain",
            now = evening,
            conversation = question,
        )

        assertTrue(result is ChatResult.Reply)
        assertEquals("Recovered, Captain.", (result as ChatResult.Reply).text)
        assertEquals(1, screenTool.executions.size)
        assertEquals(3, server.requestCount)
        val first = server.takeRequest().body.readUtf8()
        val second = server.takeRequest().body.readUtf8()
        val third = server.takeRequest().body.readUtf8()
        assertTrue(first.contains("What can you do?"))
        assertTrue(second.contains("\"tool_call_id\":\"screen-call\""))
        assertTrue(third.contains("\"tool_call_id\":\"screen-call\""))
        assertTrue(third.contains("Screen contents"))
    }

    private class RecordingLog : BliziLog {
        val lines = mutableListOf<String>()

        override suspend fun debug(tag: String, message: String) {
            lines += "[D/$tag] $message"
        }

        override suspend fun info(tag: String, message: String) {
            lines += "[I/$tag] $message"
        }

        override suspend fun warn(tag: String, message: String) {
            lines += "[W/$tag] $message"
        }

        override suspend fun error(tag: String, message: String, throwable: Throwable?) {
            lines += "[E/$tag] $message"
        }
    }

    private class TestTool(
        override val spec: ToolSpec,
        private val result: String,
        override val endsTurn: Boolean = false,
    ) : Tool {
        constructor(name: String, result: String, endsTurn: Boolean = false) : this(
            ToolSpec(name, "Test $name tool", buildJsonObject { put("type", "object") }),
            result,
            endsTurn,
        )

        val executions = mutableListOf<String>()

        override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome {
            executions += spec.name
            return ToolOutcome(result)
        }

        override suspend fun execute(
            arguments: JsonObject,
            settings: ToolSettings,
            context: ToolContext,
        ): ToolOutcome = execute(arguments, settings)
    }
}
