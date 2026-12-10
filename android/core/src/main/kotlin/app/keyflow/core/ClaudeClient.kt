package app.keyflow.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Claude via the Anthropic Messages API, streamed over HTTPS.
 * Raw HTTP because there is no official Anthropic SDK for Android/Kotlin.
 */
class ClaudeClient(
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL,
    private val prompts: PromptBuilder,
    private val endpoint: String = API_URL,
    private val http: OkHttpClient = sharedHttp,
) {
    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        const val API_URL = "https://api.anthropic.com/v1/messages"
        private const val API_VERSION = "2026-10-21"
        private const val FALLBACK_BETA = "server-side-fallback-2026-07-01"

        /** Models offered in settings: id to label. */
        val MODELS = listOf(
            "claude-opus-5-5" to "Claude Opus 5.5 (best quality)",
            "claude-sonnet-5-5" to "Claude Sonnet 5.5 (balanced)",
            "claude-haiku-5-5" to "Claude Haiku 5.5 (fastest)",
        )

        private val sharedHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
        private val JSON = "application/json".toMediaType()
    }

    @Volatile private var call: Call? = null

    /** Server-side refusal fallback exists on these models (not Haiku). */
    private val supportsFallbacks =
        listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-opus-5", "claude-fable-5").any { model.startsWith(it) }

    fun requestBody(req: TransformRequest): String {
        val maxTokens = minOf(req.text.length * 2 + 2048, 32_000)
        return buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            put("stream", true)
            put("system", prompts.system(req))
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "user"); put("content", prompts.user(req)) })
            })
            // Rewrites are simple: low effort keeps latency down on a phone.
            put("output_config", buildJsonObject { put("effort", "low") })
            if (supportsFallbacks) put("fallbacks", JsonPrimitive("default"))
        }.toString()
    }

    /** Blocking; call from a background thread. Returns the cleaned final text. */
    fun transform(req: TransformRequest, onEvent: (SseParser.Event) -> Unit = {}): String {
        if (apiKey.isBlank()) throw AiException.MissingKey()
        val builder = Request.Builder()
            .url(endpoint)
            .header("x-api-key", apiKey)
            .header("anthropic-version", API_VERSION)
            .post(requestBody(req).toRequestBody(JSON))
        if (supportsFallbacks) builder.header("anthropic-beta", FALLBACK_BETA)
        val c = http.newCall(builder.build())
        call = c
        val parser = SseParser()
        try {
            c.execute().use { resp ->
                if (!resp.isSuccessful) throw mapError(resp.code, resp.body?.string().orEmpty())
                val source = resp.body!!.source()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    parser.line(line).forEach(onEvent)
                }
                parser.finish().forEach(onEvent)
            }
        } catch (e: IOException) {
            if (c.isCanceled()) throw CancelledException()
            throw AiException.Network(e.message ?: "")
        }
        parser.error?.let { throw if (it.contains("overloaded", true)) AiException.Overloaded() else AiException.Api(it) }
        if (parser.stopReason == "refusal") throw AiException.Refused()
        return OutputCleaner.clean(req.text, parser.text.toString())
    }

    fun cancel() { call?.cancel() }

    class CancelledException : Exception("cancelled")
}

internal fun mapError(code: Int, body: String): AiException {
    val msg = runCatching {
        Json.parseToJsonElement(body).jsonObject["error"]!!.jsonObject["message"]!!.jsonPrimitive.content
    }.getOrNull() ?: "HTTP $code"
    return when (code) {
        401, 403 -> AiException.Unauthorized()
        429 -> AiException.RateLimited()
        503, 529 -> AiException.Overloaded()
        else -> AiException.Api(msg)
    }
}
