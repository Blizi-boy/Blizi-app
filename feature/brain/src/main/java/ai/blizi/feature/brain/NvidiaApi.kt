package ai.blizi.feature.brain

import ai.blizi.core.common.log.ConnectionResult
import ai.blizi.feature.brain.ContentPart
import ai.blizi.feature.tools.ToolCall
import ai.blizi.feature.tools.ToolSpec
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Client for NVIDIA's OpenAI-compatible NIM API (https://integrate.api.nvidia.com/v1).
 *
 * - [verifyKey] sends a tiny 4-token chat completion. `GET /v1/models` is NOT used for that
 *   because it answers 200 even without a valid key; a chat completion enforces auth (401/403).
 * - [chat] sends the personality system prompt plus the trimmed conversation and extracts the
 *   assistant's text reply. It never throws for network/HTTP/parse problems; callers get a
 *   structured outcome with a user-safe message.
 *
 * The API key is only ever placed in the Authorization header. It is never logged and never
 * included in a [ConnectionResult] or any chat outcome.
 *
 * On 2027-01-01 `qwen/qwen4-35b-a3b` and `google/gemma-3-12b-it` were still listed by
 * `/v1/models`, but chat completions returned HTTP 404 ("Function ... not found for account")
 * for the user's key. `nvidia/nemotron-3.5-lightning-30b-a3b` answered in about a second when
 * `chat_template_kwargs.enable_thinking` was false; `poolside/laguna-xs-2.1` answered cleanly
 * with standard parameters. Their chat schemas have no `tools`/`tool_calls` support though, so
 * they can only do plain text. `/v1/models` advertises `supports_tools` only for
 * `moonshotai/kimi-k3.1-pro` and `qwen/qwen4-35b-a3b`; Kimi is the chat/tool model and Laguna
 * remains the text fallback.
 */
class NvidiaApi(
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = DEFAULT_BASE_URL,
    private val testModel: String = DEFAULT_TEST_MODEL,
    private val chatModel: String = DEFAULT_CHAT_MODEL,
) {
    private val chatCompletionsUrl = baseUrl.trimEnd('/') + "/chat/completions"

    suspend fun verifyKey(apiKey: String): ConnectionResult {
        val key = apiKey.trim()
        if (key.isEmpty()) return ConnectionResult.Failure("Enter an NVIDIA API key first.")

        // Try with thinking disabled first (for Kimi), then fall back to no chat_template_kwargs on 400/422.
        val payloadWithThinkingOff = buildJsonObject {
            put("model", testModel)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", "Reply with: OK")
                        },
                    )
                },
            )
            put("max_tokens", 4)
            put("temperature", 0)
            applyThinkingOff(testModel)
            put("stream", false)
        }.toString()

        val payloadNoThinking = buildJsonObject {
            put("model", testModel)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", "Reply with: OK")
                        },
                    )
                },
            )
            put("max_tokens", 4)
            put("temperature", 0)
            put("stream", false)
        }.toString()

        // Try with chat_template_kwargs first
        var request = request(key, payloadWithThinkingOff)
        var response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            return ConnectionResult.Failure(
                if (e is SocketTimeoutException) {
                    "NVIDIA took too long to respond (timeout). Check the connection and try again."
                } else {
                    "Could not reach NVIDIA (${e.javaClass.simpleName}). Check the connection and try again."
                },
            )
        }
        var code = response.code
        response.close()

        // If rejected due to chat_template_kwargs, retry without it
        if (code == 400 || code == 422) {
            request = request(key, payloadNoThinking)
            response = try {
                client.newCall(request).await()
            } catch (e: IOException) {
                return ConnectionResult.Failure(
                    if (e is SocketTimeoutException) {
                        "NVIDIA took too long to respond (timeout). Check the connection and try again."
                    } else {
                        "Could not reach NVIDIA (${e.javaClass.simpleName}). Check the connection and try again."
                    },
                )
            }
            code = response.code
            response.close()
        }

        return interpret(code)
    }

    /**
     * Sends one chat completion request to [model]: [systemPrompt] first, then [turns] in order.
     * A blank reply, malformed body or transport error comes back as a structured failure.
     */
    internal suspend fun chat(
        apiKey: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        model: String = chatModel,
        maxTokens: Int = DEFAULT_CHAT_MAX_TOKENS,
    ): NvidiaChatOutcome {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return NvidiaChatOutcome.Failure(
                "No NVIDIA API key is saved. Add your key in Settings.",
                NvidiaChatOutcome.Failure.Kind.AUTH,
            )
        }
        val payload = buildJsonObject {
            put("model", model)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    turns.forEach { turn ->
                        add(
                            buildJsonObject {
                                put("role", turn.role.wire)
                                putContent("content", turn.content)
                            },
                        )
                    }
                },
            )
            put("max_tokens", maxTokens)
            put("temperature", DEFAULT_CHAT_TEMPERATURE)
            applyThinkingOff(model)
            put("stream", false)
        }.toString()

        return try {
            client.newCall(request(key, payload)).await().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.code !in 200..299) {
                    httpFailure(response.code, model, body)
                } else {
                    parseChatBody(body)
                }
            }
        } catch (e: IOException) {
            NvidiaChatOutcome.Failure(chatNetworkMessage(e), NvidiaChatOutcome.Failure.Kind.NETWORK)
        }
    }

    /**
     * Sends a chat completion with [tools] advertised to the model. The model may respond with
     * plain text ([NvidiaChatOutcome.Success]) or with one or more tool calls
     * ([NvidiaChatOutcome.ToolCalls]). When [tools] is empty, `tools` and `tool_choice` are
     * omitted so plain-text models that do not declare tool support are not sent tool fields.
     */
    internal suspend fun chatWithTools(
        apiKey: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        tools: List<ToolSpec>,
        model: String = chatModel,
        maxTokens: Int = DEFAULT_CHAT_MAX_TOKENS,
    ): NvidiaChatOutcome {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return NvidiaChatOutcome.Failure(
                "No NVIDIA API key is saved. Add your key in Settings.",
                NvidiaChatOutcome.Failure.Kind.AUTH,
            )
        }

        // Build payload with thinking off, and a fallback without chat_template_kwargs
        val payloadWithThinkingOff = buildJsonObject {
            put("model", model)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    turns.forEach { turn ->
                        add(
                            buildJsonObject {
                                put("role", turn.role.wire)
                                putContent("content", turn.content)
                                if (turn.toolCalls.isNotEmpty()) {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            turn.toolCalls.forEach { call ->
                                                add(
                                                    buildJsonObject {
                                                        put("id", call.id)
                                                        put("type", "function")
                                                        put(
                                                            "function",
                                                            buildJsonObject {
                                                                put("name", call.name)
                                                                put("arguments", call.arguments)
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                                if (turn.toolCallId != null && turn.role == ChatRole.TOOL) {
                                    put("tool_call_id", turn.toolCallId)
                                }
                            },
                        )
                    }
                },
            )
            put("max_tokens", maxTokens)
            put("temperature", DEFAULT_CHAT_TEMPERATURE)
            if (tools.isNotEmpty()) {
                put("tool_choice", "auto")
                put("tools", buildJsonArray { tools.forEach { spec -> add(toolSpecEntry(spec)) } })
            }
            applyThinkingOff(model)
            put("stream", false)
        }.toString()

        val payloadNoThinking = buildJsonObject {
            put("model", model)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    turns.forEach { turn ->
                        add(
                            buildJsonObject {
                                put("role", turn.role.wire)
                                putContent("content", turn.content)
                                if (turn.toolCalls.isNotEmpty()) {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            turn.toolCalls.forEach { call ->
                                                add(
                                                    buildJsonObject {
                                                        put("id", call.id)
                                                        put("type", "function")
                                                        put(
                                                            "function",
                                                            buildJsonObject {
                                                                put("name", call.name)
                                                                put("arguments", call.arguments)
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                                if (turn.toolCallId != null && turn.role == ChatRole.TOOL) {
                                    put("tool_call_id", turn.toolCallId)
                                }
                            },
                        )
                    }
                },
            )
            put("max_tokens", maxTokens)
            put("temperature", DEFAULT_CHAT_TEMPERATURE)
            if (tools.isNotEmpty()) {
                put("tool_choice", "auto")
                put("tools", buildJsonArray { tools.forEach { spec -> add(toolSpecEntry(spec)) } })
            }
            put("stream", false)
        }.toString()

        // Try with thinking off first, then retry without chat_template_kwargs on 400/422
        var request = request(key, payloadWithThinkingOff)
        var response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            return NvidiaChatOutcome.Failure(chatNetworkMessage(e), NvidiaChatOutcome.Failure.Kind.NETWORK)
        }
        var code = response.code
        var body = response.body?.string().orEmpty()
        response.close()

        if (code == 400 || code == 422) {
            request = request(key, payloadNoThinking)
            response = try {
                client.newCall(request).await()
            } catch (e: IOException) {
                return NvidiaChatOutcome.Failure(chatNetworkMessage(e), NvidiaChatOutcome.Failure.Kind.NETWORK)
            }
            code = response.code
            body = response.body?.string().orEmpty()
            response.close()
        }

        if (code !in 200..299) {
            return httpFailure(code, model, body)
        } else {
            return parseChatWithToolsBody(body)
        }
    }

    private fun toolSpecEntry(spec: ToolSpec) = buildJsonObject {
        put("type", "function")
        put(
            "function",
            buildJsonObject {
                put("name", spec.name)
                put("description", spec.description)
                put("parameters", spec.parameters)
            },
        )
    }

    private fun parseChatWithToolsBody(body: String): NvidiaChatOutcome {
        val root = try {
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            null
        } as? JsonObject
            ?: return NvidiaChatOutcome.Failure(
                "NVIDIA sent a reply I could not read.",
                NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY,
            )
        val choices = root["choices"] as? JsonArray
            ?: return NvidiaChatOutcome.Failure(
                "NVIDIA sent a reply I could not read.",
                NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY,
            )
        val first = choices.firstOrNull() as? JsonObject
        val message = first?.get("message") as? JsonObject
        val content = (message?.get("content") as? JsonPrimitive)?.contentOrNull?.trim()

        // Check for tool calls
        val toolCallsArray = message?.get("tool_calls") as? JsonArray
        if (toolCallsArray != null && toolCallsArray.isNotEmpty()) {
            val calls = mutableListOf<ToolCall>()
            toolCallsArray.forEachIndexed { index, element ->
                val callObj = element as? JsonObject ?: return@forEachIndexed
                val function = callObj.get("function") as? JsonObject ?: return@forEachIndexed
                val name = (function.get("name") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) return@forEachIndexed
                val rawId = (callObj.get("id") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val arguments = when (val raw = function.get("arguments")) {
                    is JsonObject -> raw.toString()
                    is JsonArray -> raw.toString()
                    is JsonPrimitive -> raw.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "{}"
                    else -> "{}"
                }
                calls.add(
                    ToolCall(
                        id = rawId.ifEmpty { "call_blizi_${index + 1}" },
                        name = name,
                        arguments = arguments,
                    ),
                )
            }
            if (calls.isEmpty()) {
                return NvidiaChatOutcome.Failure(
                    "NVIDIA sent a tool request I could not read.",
                    NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY,
                )
            }
            return NvidiaChatOutcome.ToolCalls(calls)
        }

        // No tool calls — return text
        if (content.isNullOrEmpty()) {
            return NvidiaChatOutcome.Failure(
                "NVIDIA returned an empty reply.",
                NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY,
            )
        }
        return NvidiaChatOutcome.Success(content)
    }

    private fun request(key: String, payload: String): Request = Request.Builder()
        .url(chatCompletionsUrl)
        .header("Authorization", "Bearer $key")
        .header("Accept", "application/json")
        .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        .build()

    /** Serializes message content which can be a plain String or List<ContentPart> (for vision). */
    private fun JsonObjectBuilder.putContent(key: String, content: Any) {
        when (content) {
            is String -> put(key, content)
            is List<*> -> {
                val arr = buildJsonArray {
                    for (part in content) {
                        when (part) {
                            is ContentPart.Text -> add(buildJsonObject {
                                put("type", "text")
                                put("text", part.text)
                            })
                            is ContentPart.ImageUrl -> add(buildJsonObject {
                                put("type", "image_url")
                                put("image_url", buildJsonObject {
                                    put("url", part.imageUrl.url)
                                    put("detail", part.imageUrl.detail)
                                })
                            })
                        }
                    }
                }
                put(key, arr)
            }
            else -> put(key, content.toString())
        }
    }

    /**
     * Some reasoning models spend the whole token budget on hidden reasoning and leave
     * `message.content` empty unless thinking is switched off in the chat template.
     */
    private fun JsonObjectBuilder.applyThinkingOff(model: String) {
        if (model in THINKING_OFF_MODELS) {
            put(
                "chat_template_kwargs",
                buildJsonObject { put("enable_thinking", false) },
            )
        }
    }

    private fun interpret(code: Int): ConnectionResult = when {
        code in 200..299 -> ConnectionResult.Success("Connected. $testModel responded.")
        code == 401 || code == 403 -> ConnectionResult.Failure("Key rejected (HTTP $code). Check the key and try again.")
        code == 404 -> ConnectionResult.Failure("Test model \"$testModel\" is not available on this account (HTTP 404).")
        code == 410 -> ConnectionResult.Failure("Test model \"$testModel\" has been retired by NVIDIA (HTTP 410).")
        code == 429 -> ConnectionResult.Failure("NVIDIA rate limit reached (HTTP 429). Try again shortly.")
        code in 500..599 -> ConnectionResult.Failure("NVIDIA service error (HTTP $code). Try again shortly.")
        else -> ConnectionResult.Failure("Unexpected response from NVIDIA (HTTP $code).")
    }

    private fun httpFailure(code: Int, model: String, body: String = ""): NvidiaChatOutcome.Failure {
        val safeBody = body.take(200)
        return when (code) {
            401, 403 -> NvidiaChatOutcome.Failure(
                "NVIDIA rejected the API key (HTTP $code). Check it in Settings.",
                NvidiaChatOutcome.Failure.Kind.AUTH,
                httpCode = code,
            )
            404, 410 -> NvidiaChatOutcome.Failure(
                "The NVIDIA model $model is not available (HTTP $code)." +
                    if (safeBody.isNotEmpty()) " Detail: $safeBody" else "",
                NvidiaChatOutcome.Failure.Kind.MODEL_UNAVAILABLE,
                httpCode = code,
            )
            429 -> NvidiaChatOutcome.Failure(
                "NVIDIA's rate limit is busy (HTTP 429). Try again in a moment.",
                NvidiaChatOutcome.Failure.Kind.RATE_LIMITED,
                httpCode = code,
            )
            in 500..599 -> NvidiaChatOutcome.Failure(
                "NVIDIA had a service problem (HTTP $code). Try again shortly." +
                    if (safeBody.isNotEmpty()) " Detail: $safeBody" else "",
                NvidiaChatOutcome.Failure.Kind.SERVICE,
                httpCode = code,
            )
            else -> NvidiaChatOutcome.Failure(
                "NVIDIA returned an unexpected response (HTTP $code)." +
                    if (safeBody.isNotEmpty()) " Detail: $safeBody" else "",
                NvidiaChatOutcome.Failure.Kind.OTHER,
                httpCode = code,
            )
        }
    }

    private fun parseChatBody(body: String): NvidiaChatOutcome {
        val root = try {
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            null
        } as? JsonObject
            ?: return NvidiaChatOutcome.Failure(
                "NVIDIA sent a reply I could not read.",
                NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY,
            )
        val choices = root["choices"] as? JsonArray
            ?: return NvidiaChatOutcome.Failure(
                "NVIDIA sent a reply I could not read.",
                NvidiaChatOutcome.Failure.Kind.UNREADABLE_REPLY,
            )
        val first = choices.firstOrNull() as? JsonObject
        val message = first?.get("message") as? JsonObject
        val content = (message?.get("content") as? JsonPrimitive)?.contentOrNull?.trim()
        if (content.isNullOrEmpty()) {
            return NvidiaChatOutcome.Failure(
                "NVIDIA returned an empty reply.",
                NvidiaChatOutcome.Failure.Kind.EMPTY_REPLY,
            )
        }
        return NvidiaChatOutcome.Success(content)
    }

    private fun chatNetworkMessage(e: IOException): String = when (e) {
        is SocketTimeoutException -> "NVIDIA took too long to answer. Check your connection and try again."
        is UnknownHostException -> "I could not find NVIDIA. Check your internet connection and try again."
        is ConnectException -> "I could not connect to NVIDIA. Check your connection and try again."
        is SSLException -> "The secure connection to NVIDIA failed. Try again shortly."
        else -> "Could not reach NVIDIA (${e.javaClass.simpleName}). Check the connection and try again."
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://integrate.api.nvidia.com/v1"

        /** Live text-only model used for the credential ping (checked 2027-01-01). */
        const val DEFAULT_TEST_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"

        /**
         * Chat model used by the working web app (server.ts). Supports standard parameters,
         * no tool_calls needed here because we pass tools only when registry is non-empty.
         */
        const val DEFAULT_CHAT_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"

        /** Secondary live model tried when the primary reply is empty, unreadable or unavailable. */
        const val DEFAULT_FALLBACK_MODEL = "poolside/laguna-xs-2.1"

        /**
         * Models that put the answer in hidden reasoning tokens unless thinking is disabled.
         * Both the lightning verification model and the Kimi chat model would otherwise spend
         * the small reply budget on hidden reasoning.
         */
        private val THINKING_OFF_MODELS = setOf(DEFAULT_CHAT_MODEL, DEFAULT_TEST_MODEL)

        const val DEFAULT_CHAT_MAX_TOKENS = 400
        private const val DEFAULT_CHAT_TEMPERATURE = 0.6

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { runCatching { cancel() } }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }

            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
        },
    )
}
