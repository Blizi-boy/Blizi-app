package ai.blizi.feature.voice

import ai.blizi.core.common.log.ConnectionResult
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Minimal client for Fish Audio (https://api.fish.audio).
 *
 * Phase 1 uses two documented read-only endpoints to verify the setup without spending
 * synthesis credits:
 *  1. `GET /apikey/self` — introspects the bearer key (401 when the key is invalid);
 *  2. `GET /model/{id}` — checks the configured voice model exists and is trained.
 *
 * The API key only ever travels in the Authorization header. It is never logged and never
 * included in a [ConnectionResult].
 */
class FishAudioApi(
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = DEFAULT_BASE_URL,
) {
    private val root: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()
    private val selfUrl: HttpUrl = root.newBuilder().addPathSegment("apikey").addPathSegment("self").build()

    suspend fun verify(fishApiKey: String, voiceId: String): ConnectionResult {
        val key = fishApiKey.trim()
        val voice = voiceId.trim()
        if (key.isEmpty()) return ConnectionResult.Failure("Enter a Fish Audio API key first.")

        val keyResponse = try {
            get(selfUrl, key)
        } catch (e: IOException) {
            return unreachable(e)
        }

        when (keyResponse.code) {
            401, 403 -> return ConnectionResult.Failure("Key rejected (HTTP ${keyResponse.code}). Check the key and try again.")
            in 200..299 -> Unit
            else -> return ConnectionResult.Failure(httpFailure(keyResponse.code))
        }

        val keyInfo = parseJsonObject(keyResponse.body)
        val scopes = keyInfo?.stringList("effective_scopes").orEmpty()
        if (scopes.isNotEmpty() && "tts:write" !in scopes) {
            return ConnectionResult.Failure("Key is valid but lacks the tts:write scope needed for speech.")
        }

        if (voice.isEmpty()) {
            return ConnectionResult.Success("Key verified. Add a voice model ID to finish voice setup.")
        }

        val voiceUrl = root.newBuilder().addPathSegment("model").addPathSegment(voice).build()
        val voiceResponse = try {
            get(voiceUrl, key)
        } catch (e: IOException) {
            return unreachable(e)
        }

        when {
            voiceResponse.code == 404 ->
                return ConnectionResult.Failure("Voice model ID was not found (HTTP 404). Check the ID and try again.")
            voiceResponse.code == 401 || voiceResponse.code == 403 ->
                return ConnectionResult.Failure("Key rejected (HTTP ${voiceResponse.code}). Check the key and try again.")
            voiceResponse.code !in 200..299 ->
                return ConnectionResult.Failure(httpFailure(voiceResponse.code))
        }

        val model = parseJsonObject(voiceResponse.body)
        val state = model?.stringField("state") ?: "unknown"
        if (state != "trained") {
            return ConnectionResult.Failure("Key verified, but the voice model is not ready (state: $state).")
        }
        val title = model?.stringField("title")?.trim()?.take(MAX_TITLE_LENGTH)?.ifEmpty { null }
        val detail = if (title != null) {
            "Key verified. Voice model \"$title\" is ready."
        } else {
            "Key verified. Voice model is ready."
        }
        return ConnectionResult.Success(detail)
    }

    private suspend fun get(url: HttpUrl, key: String): HttpResult {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .get()
            .build()
        return client.newCall(request).await().use { response ->
            HttpResult(code = response.code, body = response.body?.string().orEmpty())
        }
    }

    private fun unreachable(e: IOException): ConnectionResult.Failure =
        ConnectionResult.Failure("Could not reach Fish Audio (${e.javaClass.simpleName}). Check the connection and try again.")

    private fun httpFailure(code: Int): String = when {
        code == 429 -> "Fish Audio rate limit reached (HTTP 429). Try again shortly."
        code in 500..599 -> "Fish Audio service error (HTTP $code). Try again shortly."
        else -> "Unexpected response from Fish Audio (HTTP $code)."
    }

    private data class HttpResult(val code: Int, val body: String)

    companion object {
        const val DEFAULT_BASE_URL = "https://api.fish.audio"
        private const val MAX_TITLE_LENGTH = 48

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

private fun parseJsonObject(body: String): JsonObject? = try {
    Json.parseToJsonElement(body).jsonObject
} catch (_: RuntimeException) {
    null
}

private fun JsonObject.stringField(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.stringList(name: String): List<String> =
    (this[name] as? JsonArray)?.mapNotNull { element ->
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    }.orEmpty()
