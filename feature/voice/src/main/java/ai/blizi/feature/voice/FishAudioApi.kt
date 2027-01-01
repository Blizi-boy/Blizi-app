package ai.blizi.feature.voice

import ai.blizi.core.common.log.ConnectionResult
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Builds a default OkHttpClient with generous timeouts for voice synthesis. */
private fun defaultClient(): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(16, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

/**
 * Result of a Fish Audio text-to-speech request.
 */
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

        val hasScopes = keyResponse.body.contains("\"effective_scopes\"")
        if (hasScopes && !extractStringArrayContains(keyResponse.body, "effective_scopes", "tts:write")) {
            return ConnectionResult.Failure(
                "Key is valid, but it lacks the tts:write scope needed for speech. " +
                    "Create a new key at fish.audio → API Keys and paste it here.",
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
            voiceResponse.code == 404 -> return ConnectionResult.Failure("Voice model ID was not found (HTTP 404). Check the ID and try again.")
            voiceResponse.code == 401 || voiceResponse.code == 403 -> return ConnectionResult.Failure(
                "Fish Audio rejected the key when reading the voice model (HTTP ${voiceResponse.code})" +
                    "${safeDetail(voiceResponse.body, key)}. Check that the key has the tts:write scope.",
            )
            voiceResponse.code !in 200..299 -> return ConnectionResult.Failure(verifyHttpFailure(voiceResponse.code))
        }

        val state = extractStringField(voiceResponse.body, "state") ?: "unknown"
        if (state != "trained") {
            return ConnectionResult.Failure("Key verified, but the voice model is not ready (state: $state).")
        }
        val title = extractStringField(voiceResponse.body, "title")?.trim()?.take(MAX_TITLE_LENGTH)?.ifEmpty { null }
        val detail = if (title != null) {
            "Key verified. Voice model \"$title\" is ready."
        } else {
            "Key verified. Voice model is ready."
        }
        return ConnectionResult.Success(detail)
    }

    // ---- speech ------------------------------------------------------------------------

    /**
     * Synthesizes [text] in the configured Fish voice, returning raw 16-bit mono PCM the caller
     * can play and measure. Never throws for network/HTTP/parse problems.
     *
     * Falls back through the model chain when a model returns a retryable error (402, 404,
     * 429, 5xx, network timeout, empty audio, or a text response). Stops immediately on 401
     * or 403.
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

        val models = modelChain(ttsModel)
        var lastFailure: FishSpeechResult.Failure? = null

        for (model in models) {
            val result = tryOneModel(key, voice, speech, model)
            when (result) {
                is FishSpeechResult.Audio -> return result
                is FishSpeechResult.Failure -> {
                    lastFailure = result
                    if (result.kind == FishSpeechResult.Failure.Kind.AUTH) {
                        return result // 401/403: stop fallback immediately
                    }
                    // Retryable: try the next model
                }
            }
        }

        return FishSpeechResult.Failure(
            "Fish Audio could not synthesize speech with any available TTS model. " +
                (lastFailure?.reason ?: "Service unavailable."),
            lastFailure?.kind ?: FishSpeechResult.Failure.Kind.SERVICE,
        )
    }

    private fun modelChain(ttsModel: String): List<String> {
        val fallbackModels = listOf("s3-pro", "s2.1-pro", "s2.1-pro-free", "s3-pro-free")
        return listOf(ttsModel) + fallbackModels.filter { it != ttsModel }
    }

    private suspend fun tryOneModel(
        key: String,
        voice: String,
        speech: String,
        model: String,
    ): FishSpeechResult {
        val payload = buildJsonObject {
            put("text", speech)
            put("reference_id", voice)
            put("format", REQUEST_FORMAT)
            put("sample_rate", pcmSampleRate)
            put("latency", ttsLatency)
        }.toString()

        val request = Request.Builder()
            .url(ttsUrl)
            .header("Authorization", "Bearer $key")
            .header("Accept", "audio/pcm")
            .header("model", model)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = try {
            withContext(Dispatchers.IO) { client.newCall(request).execute() }
        } catch (e: IOException) {
            return FishSpeechResult.Failure(networkMessage(e), FishSpeechResult.Failure.Kind.NETWORK)
        }

        return response.use { res ->
            val contentType = res.header("Content-Type").orEmpty()
            if (res.code !in 200..299) {
                val errorCode = res.header("x-fish-error-code").orEmpty()
                val body = runCatching { res.body?.string().orEmpty() }.getOrDefault("").take(MAX_ERROR_BODY)
                return@use FishSpeechResult.Failure(
                    reason = ttsHttpFailure(res.code, body, key, errorCode),
                    kind = ttsHttpFailureKind(res.code, errorCode),
                )
            }
            if (contentType.startsWith("application/json", ignoreCase = true) ||
                contentType.startsWith("text/", ignoreCase = true)
            ) {
                return@use FishSpeechResult.Failure(
                    "Fish Audio returned text instead of speech audio.",
                    FishSpeechResult.Failure.Kind.OTHER,
                )
            }
            val bytes = res.body?.bytes() ?: ByteArray(0)
            val usable = (bytes.size / 2) * 2
            if (usable == 0) {
                return@use FishSpeechResult.Failure(
                    "Fish Audio returned no audio.",
                    FishSpeechResult.Failure.Kind.EMPTY_AUDIO,
                )
            }
            FishSpeechResult.Audio(pcm = bytes.copyOf(usable), sampleRate = pcmSampleRate)
        }
    }

    // ---- HTTP helpers --------------------------------------------------------------------

    private suspend fun get(url: HttpUrl, key: String): HttpResult {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                HttpResult(code = response.code, body = response.body?.string().orEmpty())
            }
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
        if (e is SocketTimeoutException) {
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
            in 500..599 -> "Fish Audio service error (HTTP $code). Try again shortly."
            else -> "Fish Audio returned an unexpected response when speaking (HTTP $code)$detail."
        }
    }

    private fun ttsHttpFailureKind(code: Int, errorCode: String): FishSpeechResult.Failure.Kind = when (code) {
        401, 403 -> FishSpeechResult.Failure.Kind.AUTH
        402 -> FishSpeechResult.Failure.Kind.PAYMENT
        429 -> FishSpeechResult.Failure.Kind.RATE_LIMITED
        400, 404, 415, 422 -> FishSpeechResult.Failure.Kind.INVALID_REQUEST
        in 500..599 -> FishSpeechResult.Failure.Kind.SERVICE
        else -> FishSpeechResult.Failure.Kind.OTHER
    }

    // ---- JSON helpers (simple string extraction, no kotlinx.serialization dependency) -----

    private fun extractStringField(json: String, field: String): String? {
        val key = "\"$field\":\""
        val startIdx = json.indexOf(key)
        if (startIdx < 0) return null
        val valueStart = startIdx + key.length
        val endIdx = json.indexOf('"', valueStart)
        if (endIdx < 0) return null
        return json.substring(valueStart, endIdx)
    }

    private fun extractStringArrayContains(json: String, field: String, value: String): Boolean {
        val key = "\"$field\":["
        val startIdx = json.indexOf(key)
        if (startIdx < 0) return false
        val arrayStart = startIdx + key.length
        val endIdx = json.indexOf(']', arrayStart)
        if (endIdx < 0) return false
        val arrayContent = json.substring(arrayStart, endIdx)
        return arrayContent.contains("\"$value\"")
    }

    private fun safeDetail(body: String, key: String): String {
        // Redact any reflected key from the server detail before showing it to the user.
        val sanitized = body.replace(key, "[redacted]", ignoreCase = true)
        return sanitized.take(MAX_SERVER_DETAIL).let { if (it.isNotEmpty()) " ($it)" else "" }
    }

    /** HTTP request result pairing a status code with the response body. */
    private data class HttpResult(val code: Int, val body: String)

    companion object {
        const val DEFAULT_BASE_URL = "https://api.fish.audio"

        /**
         * S3 Pro is Fish Audio's production TTS model. S3 Pro Free is the same model at $0
         * under fair-use limits, so the voice loop works even on a zero-balance account.
         */
        const val DEFAULT_TTS_MODEL = "s3-pro"
        const val REQUEST_FORMAT = "pcm"
        const val DEFAULT_PCM_SAMPLE_RATE = 24000
        const val DEFAULT_TTS_LATENCY = "balanced"

        private const val MAX_TITLE_LENGTH = 48
        private const val MAX_SERVER_DETAIL = 80
        // Large enough that a reflected key cannot be cut in half before redaction.
        private const val MAX_ERROR_BODY = 65_536
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
