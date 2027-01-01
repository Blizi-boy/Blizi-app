package ai.blizi.app

import ai.blizi.core.common.log.ConnectionResult
import ai.blizi.core.data.secrets.KeystoreSecretStore
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.feature.voice.FishAudioApi
import ai.blizi.feature.voice.FishKeyShape
import ai.blizi.feature.voice.FishSpeechResult
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TEMPORARY diagnostic (removed after use). Never writes the API key, voice id or full
 * response bodies to disk; only status codes, timings, sizes and non-secret metadata.
 */
@RunWith(AndroidJUnit4::class)
class FishDiagTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = File(context.filesDir, "fish_diag.txt")

    private fun record(line: String) {
        out.appendText(line + "\n")
        println("FISHDIAG $line")
    }

    private fun safeBody(body: String, key: String): String {
        val obj = runCatching { JSONObject(body) }.getOrNull() ?: return "nonjson(len=${body.length})"
        val parts = listOf("status", "message", "reason").mapNotNull { name ->
            if (obj.has(name)) "$name=${obj.optString(name).replace(key, "***").take(140)}" else null
        }
        return parts.joinToString("; ").ifEmpty { "json(keys=${obj.keys().asSequence().take(8).joinToString(",")})" }
    }

    private fun probe(
        client: OkHttpClient,
        label: String,
        method: String,
        url: String,
        key: String,
        jsonBody: String?,
        model: String?,
    ) {
        val started = System.nanoTime()
        try {
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .header("Accept", if (jsonBody == null) "application/json" else "audio/pcm")
            if (jsonBody != null) {
                builder.header("Content-Type", "application/json; charset=utf-8")
                if (model != null) builder.header("model", model)
                builder.post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            } else {
                builder.get()
            }
            client.newCall(builder.build()).execute().use { res ->
                val ms = (System.nanoTime() - started) / 1_000_000
                val ct = res.header("Content-Type").orEmpty()
                val bytes = res.body?.bytes() ?: ByteArray(0)
                val extra = when {
                    ct.startsWith("audio/") -> {
                        val head = bytes.take(4).joinToString(" ") { "%02x".format(it) }
                        "bytes=${bytes.size} head=$head"
                    }
                    else -> safeBody(String(bytes, Charsets.UTF_8), key)
                }
                record("$label: HTTP ${res.code} in ${ms}ms ct=$ct $extra")
            }
        } catch (e: Exception) {
            val ms = (System.nanoTime() - started) / 1_000_000
            record("$label: EXCEPTION ${e.javaClass.simpleName}: ${e.message?.replace(key, "***")?.take(120)} in ${ms}ms")
        }
    }

    @Test
    fun diagnose() {
        out.writeText("")
        // Keep the app in the foreground while the network calls run.
        runCatching {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { context.startActivity(intent) }
            Thread.sleep(1500)
        }

        val repo = SettingsRepository(
            secrets = KeystoreSecretStore(context),
            prefs = context.getSharedPreferences(SettingsRepository.PREFS_NAME, Context.MODE_PRIVATE),
        )
        val key = repo.fishApiKey().orEmpty().trim()
        val voice = repo.fishVoiceId().orEmpty().trim()
        record("key shape: ${FishKeyShape.describe(key)}, voiceSet=${voice.isNotEmpty()}, voiceLen=${voice.length}")
        if (key.isEmpty() || voice.isEmpty()) {
            record("missing key or voice; stopping")
            return
        }

        val raw = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()

        record("--- basic GETs ---")
        probe(raw, "GET apikey/self", "GET", "https://api.fish.audio/apikey/self", key, null, null)
        probe(raw, "GET model", "GET", "https://api.fish.audio/model/$voice", key, null, null)

        record("--- app FishAudioApi.verify ---")
        val verifyStart = System.nanoTime()
        val verify = runBlocking { FishAudioApi().verify(key, voice) }
        val verifyMs = (System.nanoTime() - verifyStart) / 1_000_000
        when (verify) {
            is ConnectionResult.Success -> record("verify: Success in ${verifyMs}ms: ${verify.detail}")
            is ConnectionResult.Failure -> record("verify: Failure in ${verifyMs}ms: ${verify.reason}")
        }

        val text = "Hello, this is a short test."

        record("--- app FishAudioApi.synthesize (default client) ---")
        val synthStart = System.nanoTime()
        val synth = runBlocking { FishAudioApi().synthesize(key, voice, text) }
        val synthMs = (System.nanoTime() - synthStart) / 1_000_000
        when (synth) {
            is FishSpeechResult.Audio -> record(
                "synthesize: Audio in ${synthMs}ms bytes=${synth.pcm.size} rate=${synth.sampleRate} " +
                    "durMs=${synth.pcm.size / 2 * 1000L / synth.sampleRate}",
            )
            is FishSpeechResult.Failure -> record("synthesize: Failure in ${synthMs}ms kind=${synth.kind} reason=${synth.reason}")
        }

        record("--- raw POST variants (40s read timeout) ---")
        val ttsUrl = "https://api.fish.audio/v1/tts"
        // Sanity: valid auth POST with an invalid body should return quickly if POST works.
        probe(raw, "POST empty body s3-pro-free", "POST", ttsUrl, key, "{}", "s3-pro-free")
        probe(
            raw,
            "POST current payload pcm/24000/balanced s3-pro-free",
            "POST", ttsUrl, key,
            """{"text":"$text","reference_id":"$voice","format":"pcm","sample_rate":24000,"latency":"balanced"}""",
            "s3-pro-free",
        )
        probe(
            raw,
            "POST pcm no sample_rate s3-pro-free",
            "POST", ttsUrl, key,
            """{"text":"$text","reference_id":"$voice","format":"pcm","latency":"balanced"}""",
            "s3-pro-free",
        )
        probe(
            raw,
            "POST wav no sample_rate s3-pro-free",
            "POST", ttsUrl, key,
            """{"text":"$text","reference_id":"$voice","format":"wav","latency":"balanced"}""",
            "s3-pro-free",
        )
        probe(
            raw,
            "POST pcm/24000/balanced s2.1-pro-free",
            "POST", ttsUrl, key,
            """{"text":"$text","reference_id":"$voice","format":"pcm","sample_rate":24000,"latency":"balanced"}""",
            "s2.1-pro-free",
        )
        probe(
            raw,
            "POST pcm/24000/low s3-pro-free",
            "POST", ttsUrl, key,
            """{"text":"$text","reference_id":"$voice","format":"pcm","sample_rate":24000,"latency":"low"}""",
            "s3-pro-free",
        )
        record("--- done ---")
    }
}
