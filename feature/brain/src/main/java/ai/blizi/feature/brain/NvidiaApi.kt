package ai.blizi.feature.brain

import ai.blizi.core.common.log.ConnectionResult
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Minimal client for NVIDIA's OpenAI-compatible NIM API (https://integrate.api.nvidia.com/v1).
 *
 * Phase 1 only needs a credential check. `GET /v1/models` is NOT used for that because it
 * answers 200 even without a valid key; instead a tiny 4-token chat completion is sent to
 * a currently-live model, which does enforce authentication (401/403 on a bad key).
 *
 * The API key is only ever placed in the Authorization header. It is never logged and never
 * included in a [ConnectionResult].
 */
class NvidiaApi(
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = DEFAULT_BASE_URL,
    private val testModel: String = DEFAULT_TEST_MODEL,
) {
    private val chatCompletionsUrl = baseUrl.trimEnd('/') + "/chat/completions"

    suspend fun verifyKey(apiKey: String): ConnectionResult {
        val key = apiKey.trim()
        if (key.isEmpty()) return ConnectionResult.Failure("Enter an NVIDIA API key first.")

        val payload = buildJsonObject {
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

        val request = Request.Builder()
            .url(chatCompletionsUrl)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            client.newCall(request).await().use { response -> interpret(response.code) }
        } catch (e: IOException) {
            ConnectionResult.Failure(
                "Could not reach NVIDIA (${e.javaClass.simpleName}). Check the connection and try again.",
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

    companion object {
        const val DEFAULT_BASE_URL = "https://integrate.api.nvidia.com/v1"

        /**
         * Live, low-cost model used for the credential ping (confirmed live against
         * /v1/models on 2026-12-25). Revisit in Phase 3 when the brain's main model is chosen.
         */
        const val DEFAULT_TEST_MODEL = "z-ai/glm-5.3-flash"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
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
