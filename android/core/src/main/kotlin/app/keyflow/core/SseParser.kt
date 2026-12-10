package app.keyflow.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Incremental parser for the Claude Messages API server-sent event stream. Feed it lines. */
class SseParser {
    sealed interface Event {
        data class Delta(val text: String) : Event
        data object Reset : Event
    }

    val text = StringBuilder()
    var stopReason: String? = null; private set
    var error: String? = null; private set
    private val data = StringBuilder()
    private val json = Json { ignoreUnknownKeys = true }

    /** Feed one line (without the newline). Returns events produced when a frame completes. */
    fun line(line: String): List<Event> {
        val l = line.removeSuffix("\r")
        if (l.isEmpty()) return flush()
        if (l.startsWith("data:")) {
            if (data.isNotEmpty()) data.append('\n')
            data.append(l.removePrefix("data:").trimStart())
        }
        return emptyList()
    }

    fun finish(): List<Event> = flush()

    private fun flush(): List<Event> {
        if (data.isEmpty()) return emptyList()
        val raw = data.toString()
        data.clear()
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        return when (obj.str("type")) {
            "content_block_start" -> {
                val block = obj["content_block"] as? JsonObject
                if (block?.str("type") == "fallback" && text.isNotEmpty()) {
                    text.clear(); listOf(Event.Reset)
                } else emptyList()
            }
            "content_block_delta" -> {
                val delta = obj["delta"] as? JsonObject
                if (delta?.str("type") == "text_delta") {
                    val t = delta.str("text") ?: ""
                    text.append(t); listOf(Event.Delta(t))
                } else emptyList()
            }
            "message_delta" -> {
                (obj["delta"] as? JsonObject)?.str("stop_reason")?.let { stopReason = it }
                emptyList()
            }
            "error" -> {
                error = (obj["error"] as? JsonObject)?.str("message") ?: "API error"
                emptyList()
            }
            else -> emptyList()
        }
    }

    private fun JsonObject.str(key: String): String? = (this[key])?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
}
