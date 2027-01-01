package ai.blizi.feature.voice

import ai.blizi.core.common.log.ConnectionResult
import android.util.Log
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Result of a Fish Audio text-to-speech request. */
sealed interface FishSpeechResult {
    /** Raw 16-bit little-endian PCM, mono, at [sampleRate] Hz (the format requested from Fish). */
    class Audio(val pcm: ByteArray, val sampleRate: Int) : FishSpeechResult

    /** A user-safe failure reason; it never contains the API key. */
    data class Failure(val reason: String, val kind: Kind) : FishSpeechResult {
        enum class Kind {
            UNUSABLE_KEY,
            AUTH,
            PAYMENT,
            INVALID_REQUEST,
            RATE_LIMITED,
            SERVICE,
            NETWORK,
            EMPTY_AUDIO,
            OTHER,
        }
    }
}

/** Speech synthesis contract so the voice loop can be tested without the network. */
interface FishSpeechClient {
    suspend fun synthesize(fishApiKey: String, voiceId: String, text: String): FishSpeechResult
}

/**
 * Client for Fish Audio (https://api.fish.audio), checked against the live docs/OpenAPI on
 * 2026-12-25:
 *
 *  - `GET /apikey/self` introspects the bearer key (`sk-fish-…`). It accepts Classic and
 *    Scoped keys and requires no extra scope. 401 means the key is invalid or not a Fish key.
 *  - `GET /model/{id}` checks the configured voice model exists and is trained.
 *  - `POST /v1/tts` with the `model` header synthesizes speech; `format: "pcm"` returns raw
 *    16-bit mono PCM, which the app plays through AudioTrack and measures for the real level.
 *
 * The API key only ever travels in the Authorization header. It is never logged and never
 * included in a [ConnectionResult], [FishSpeechResult] or error detail.
 */
class FishAudioApi(
    private val client: OkHttpClient = defaultClient(),
    baseUrl: String = DEFAULT_BASE_URL,
    private val ttsModel: String = DEFAULT_TTS_MODEL,
    private val pcmSampleRate: Int = DEFAULT_PCM_SAMPLE_RATE,
    private val ttsLatency: String = DEFAULT_TTS_LATENCY,
) : FishSpeechClient {
    private val root: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()
    private val selfUrl: HttpUrl = root.newBuilder().addPathSegment("apikey").addPathSegment("self").build()
    private val ttsUrl: HttpUrl = root.newBuilder().addPathSegment("v1").addPathSegment("tts").build()

    // ---- setup verification ----------------------------------------------------------------

    suspend fun verify(fishApiKey: String, voiceId: String): ConnectionResult {
        val key = fishApiKey.trim()
        val voice = voiceId.trim()
        if (key.isEmpty()) return ConnectionResult.Failure("Enter a Fish Audio API key first.")

        FishKeyShape.problem(key)?.let { return ConnectionResult.Failure(it) }

        val keyResponse = try {
            get(selfUrl, key)
        } catch (e: IOException) {
            return unreachable(e)
        }

        when (keyResponse.code) {
            401, 403 -> return ConnectionResult.Failure(
                "Fish Audio rejected the key (HTTP ${keyResponse.code})${safeDetail(keyResponse.body, key)}. " +
                    "Create a new key at fish.audio → API Keys and paste it here.",
            )
            in 200..299 -> Unit
            else -> return ConnectionResult.Failure(verifyHttpFailure(keyResponse.code))
        }

        val keyInfo = parseJsonObject(keyResponse.body)
        val scopes = keyInfo?.stringList("effective_scopes").orEmpty()
        if (scopes.isNotEmpty() && "tts:write" !in scopes) {
            return ConnectionResult.Failure(
                "Key is valid, but it lacks the tts:write scope needed for speech. " +
                    "Enable \"Text to Speech\" on the key at fish.audio → API Keys.",
            )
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
                return ConnectionResult.Failure(
                    "Fish Audio rejected the key when reading the voice model (HTTP ${voiceResponse.code})" +
                        "${safeDetail(voiceResponse.body, key)}. Check that the key has the tts:write scope.",
                )
            voiceResponse.code !in 200..299 ->
                return ConnectionResult.Failure(verifyHttpFailure(voiceResponse.code))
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

    // ---- speech ----------------------------------------------------------------------------

    /**
     * Synthesizes [text] in the configured Fish voice, returning raw 16-bit mono PCM the caller
     * can play and measure. Never throws for network/HTTP/parse problems.
     */
    override suspend fun synthesize(fishApiKey: String, voiceId: String, text: String): FishSpeechResult {
        val key = fishApiKey.trim()
        val voice = voiceId.trim()
        val speech = text.trim()
        if (key.isEmpty()) {
            return FishSpeechResult.Failure("No Fish Audio API key is saved.", FishSpeechResult.Failure.Kind.UNUSABLE_KEY)
        }
        FishKeyShape.problem(key)?.let {
            return FishSpeechResult.Failure(it, FishSpeechResult.Failure.Kind.UNUSABLE_KEY)
        }
        if (voice.isEmpty()) {
            return FishSpeechResult.Failure("No Fish Audio voice model ID is saved.", FishSpeechResult.Failure.Kind.UNUSABLE_KEY)
        }
        if (speech.isEmpty()) {
            return FishSpeechResult.Failure("There is no text to speak.", FishSpeechResult.Failure.Kind.INVALID_REQUEST)
        }

        val payload = buildJsonObject {
            put("text", speech)
            put("reference_id", voice)
            put("format", REQUEST_FORMAT)
            put("sample_rate", pcmSampleRate)
            put("latency", ttsLatency)
        }.toString()

        val models = (listOf(ttsModel) + TTS_FALLBACK_MODELS).distinct()
        var lastFailure: FishSpeechResult.Failure? = null
        for (model in models) {
            val startedAt = System.nanoTime()
            val attempt = synthesizeWithModel(key, payload, model)
            when (val result = attempt.result) {
                is FishSpeechResult.Audio -> {
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                    runCatching { Log.i(LOG_TAG, "FishAudio TTS success: model=$model elapsedMs=$elapsedMs") }
                    return result
                }
                is FishSpeechResult.Failure -> {
                    if (attempt.httpCode == 401 || attempt.httpCode == 403) return result
                    if (!attempt.shouldTryNextModel()) return result
                    lastFailure = result
                }
            }
        }

        val failure = lastFailure
            ?: return FishSpeechResult.Failure(
                "Fish Audio could not synthesize speech with any available TTS model.",
                FishSpeechResult.Failure.Kind.OTHER,
            )
        return FishSpeechResult.Failure(
            "Fish Audio could not synthesize speech with any available TTS model. ${failure.reason}",
            failure.kind,
        )
    }

    private suspend fun synthesizeWithModel(key: String, payload: String, model: String): TtsAttempt {
        val request = Request.Builder()
            .url(ttsUrl)
            .header("Authorization", "Bearer $key")
            .header("Accept", "audio/pcm")
            .header("model", model)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val modelTimeoutMs = TTS_MODEL_TIMEOUTS_MS[model] ?: DEFAULT_TTS_TIMEOUT_MS
        val callTimeoutMs = client.callTimeoutMillis
            .takeIf { it > 0 }
            ?.toLong()
            ?.coerceAtMost(modelTimeoutMs)
            ?: modelTimeoutMs
        val attemptClient = client.newBuilder()
            .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val response = try {
            attemptClient.newCall(request).await()
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            return TtsAttempt(
                FishSpeechResult.Failure(networkMessage(e), FishSpeechResult.Failure.Kind.NETWORK),
            )
        }

        return try {
            response.use { res ->
                val contentType = res.header("Content-Type").orEmpty()
                if (res.code !in 200..299) {
                    val errorCode = res.header("x-fish-error-code").orEmpty()
                    val body = res.body?.string().orEmpty().take(MAX_ERROR_BODY)
                    // Redact on a body large enough to contain the whole key before any shortening.
                    return@use TtsAttempt(
                        result = FishSpeechResult.Failure(
                            reason = ttsHttpFailure(res.code, body, key, errorCode),
                            kind = ttsFailureKind(res.code, errorCode),
                        ),
                        httpCode = res.code,
                    )
                }
                if (contentType.startsWith("application/json", ignoreCase = true) ||
                    contentType.startsWith("text/", ignoreCase = true)
                ) {
                    return@use TtsAttempt(
                        result = FishSpeechResult.Failure(
                            "Fish Audio returned text instead of speech audio.",
                            FishSpeechResult.Failure.Kind.OTHER,
                        ),
                        httpCode = res.code,
                    )
                }
                val bytes = res.body?.bytes() ?: ByteArray(0)
                val usable = (bytes.size / 2) * 2
                if (usable == 0) {
                    return@use TtsAttempt(
                        result = FishSpeechResult.Failure(
                            "Fish Audio returned no audio.",
                            FishSpeechResult.Failure.Kind.EMPTY_AUDIO,
                        ),
                        httpCode = res.code,
                    )
                }
                TtsAttempt(FishSpeechResult.Audio(pcm = bytes.copyOf(usable), sampleRate = pcmSampleRate), res.code)
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            TtsAttempt(FishSpeechResult.Failure(networkMessage(e), FishSpeechResult.Failure.Kind.NETWORK))
        }
    }

    private data class TtsAttempt(val result: FishSpeechResult, val httpCode: Int? = null) {
        fun shouldTryNextModel(): Boolean {
            val failure = result as? FishSpeechResult.Failure ?: return false
            return when {
                httpCode != null && httpCode in setOf(402, 404, 429) -> true
                httpCode != null && httpCode in 500..599 -> true
                httpCode != null && httpCode in 200..299 -> true
                failure.kind == FishSpeechResult.Failure.Kind.NETWORK -> true
                failure.kind == FishSpeechResult.Failure.Kind.EMPTY_AUDIO -> true
                else -> false
            }
        }
    }

    // ---- HTTP helpers ----------------------------------------------------------------------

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
        ConnectionResult.Failure(
            if (e is SocketTimeoutException) {
                "Fish Audio took too long to answer. Check your connection and try again."
            } else {
                "Could not reach Fish Audio (${e.javaClass.simpleName}). Check the connection and try again."
            },
        )

    private fun networkMessage(e: IOException): String =
        if (e is SocketTimeoutException || e is InterruptedIOException) {
            "Fish Audio took too long to answer. Check your connection and try again."
        } else {
            "Could not reach Fish Audio (${e.javaClass.simpleName}). Check the connection and try again."
        }

    private fun verifyHttpFailure(code: Int): String = when {
        code == 402 -> "Fish Audio credit or spend limit reached (HTTP 402)."
        code == 429 -> "Fish Audio rate limit reached (HTTP 429). Try again shortly."
        code in 500..599 -> "Fish Audio service error (HTTP $code). Try again shortly."
        else -> "Unexpected response from Fish Audio (HTTP $code)."
    }

    private fun ttsFailureKind(code: Int, errorCode: String): FishSpeechResult.Failure.Kind = when {
        code == 401 -> FishSpeechResult.Failure.Kind.AUTH
        code == 402 -> FishSpeechResult.Failure.Kind.PAYMENT
        code == 403 -> if (errorCode.equals("insufficient_scope", ignoreCase = true)) {
            FishSpeechResult.Failure.Kind.AUTH
        } else {
            FishSpeechResult.Failure.Kind.OTHER
        }
        code == 400 || code == 404 || code == 415 || code == 422 -> FishSpeechResult.Failure.Kind.INVALID_REQUEST
        code == 429 -> FishSpeechResult.Failure.Kind.RATE_LIMITED
        code in 500..599 -> FishSpeechResult.Failure.Kind.SERVICE
        else -> FishSpeechResult.Failure.Kind.OTHER
    }

    private fun ttsHttpFailure(code: Int, body: String, key: String, errorCode: String): String {
        val detail = safeDetail(body, key)
        return when (code) {
            401 -> "Fish Audio rejected the key (HTTP 401)$detail. Create a new key at fish.audio → API Keys."
            402 -> "Fish Audio credit or spend limit reached (HTTP 402)$detail."
            403 -> if (errorCode.equals("insufficient_scope", ignoreCase = true) ||
                detail.contains("scope", ignoreCase = true)
            ) {
                "Fish Audio key lacks the tts:write scope (HTTP 403)$detail."
            } else {
                "Fish Audio refused the speech request (HTTP 403)$detail."
            }
            400, 404, 415, 422 -> "Fish Audio rejected the speech request (HTTP $code)$detail."
            429 -> "Fish Audio is rate-limiting speech requests (HTTP 429). Try again shortly."
            in 500..599 -> "Fish Audio had a service problem (HTTP $code). Try again shortly."
            else -> "Fish Audio returned an unexpected response when speaking (HTTP $code)$detail."
        }
    }

    /**
     * Fish's JSON error body usually says `{"status":401,"message":"...","reason":"..."}`.
     * Returns a short, key-free `": detail"` suffix (or an empty string) so failures are
     * diagnosable without ever echoing the key.
     */
    private fun safeDetail(body: String, key: String): String {
        val obj = parseJsonObject(body) ?: return ""
        val text = listOfNotNull(obj.stringField("message")?.trim(), obj.stringField("reason")?.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" - ")
        if (text.isEmpty()) return ""
        val safe = text.replace(key, "***")
            .filter { it.code in 32..126 }
            .trim()
            .take(MAX_SERVER_DETAIL)
        return if (safe.isEmpty()) "" else ": $safe"
    }

    private data class HttpResult(val code: Int, val body: String)

    companion object {
        const val DEFAULT_BASE_URL = "https://api.fish.audio"

        const val DEFAULT_TTS_MODEL = "s3-pro"
        const val DEFAULT_TTS_LATENCY = "balanced"
        const val REQUEST_FORMAT = "pcm"
        const val DEFAULT_PCM_SAMPLE_RATE = 24000

        private const val LOG_TAG = "FishAudio"
        private const val DEFAULT_TTS_TIMEOUT_MS = 20_000L
        private val TTS_FALLBACK_MODELS = listOf("s3-pro", "s2.1-pro", "s2.1-pro-free", "s3-pro-free")
        private val TTS_MODEL_TIMEOUTS_MS = mapOf(
            "s3-pro" to 20_000L,
            "s2.1-pro" to 20_000L,
            "s2.1-pro-free" to 16_000L,
            "s3-pro-free" to 16_000L,
        )
        private const val MAX_TITLE_LENGTH = 48
        private const val MAX_SERVER_DETAIL = 80
        // Large enough that a reflected key cannot be cut in half before redaction.
        private const val MAX_ERROR_BODY = 65_536
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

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
