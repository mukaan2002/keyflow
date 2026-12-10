package app.keyflow.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AppRule(val match: List<String>, val label: String, val description: String)

/** Mirror of shared/prompts.json, the single source of truth for both apps. */
@Serializable
data class PromptConfig(
    val version: Int,
    val base: String,
    val modes: Map<String, String>,
    val toneModes: List<String>,
    val context: String,
    val contextToneHint: String,
    val style: String,
    val language: String,
    val fallbackLanguage: String,
    val dictionary: String,
    val alternative: String,
    val apps: List<AppRule>,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): PromptConfig = json.decodeFromString(serializer(), text)

        /** Loads prompts.json from the classpath (core resources / Android assets are both wired to shared/). */
        fun fromResources(): PromptConfig =
            parse(PromptConfig::class.java.classLoader!!.getResource("prompts.json")!!.readText())
    }
}

class PromptBuilder(private val cfg: PromptConfig) {

    fun system(req: TransformRequest): String = buildString {
        append(cfg.base)
        append("\n\n")
        append(cfg.modes.getValue(req.mode.id).replace("{target}", req.translateTarget))
        val toneMode = req.mode.id in cfg.toneModes
        req.context?.let {
            append(cfg.context.replace("{context}", it))
            if (toneMode) append(cfg.contextToneHint)
        }
        if (toneMode) {
            req.style?.takeIf { it != "auto" && it.isNotBlank() }?.let { append(cfg.style.replace("{style}", it)) }
        }
        if (req.mode != Mode.TRANSLATE) {
            if (req.language != null) {
                append(cfg.language.replace("{language}", req.language))
            } else if (req.fallbackLanguage != null) {
                append(cfg.fallbackLanguage.replace("{language}", req.fallbackLanguage))
            }
        }
        if (req.dictionary.isNotEmpty()) append(cfg.dictionary.replace("{words}", req.dictionary.joinToString(", ")))
        if (req.avoid != null) append(cfg.alternative)
    }

    fun user(req: TransformRequest): String = buildString {
        req.avoid?.let { append("Previous suggestion (don't repeat it):\n<previous>\n").append(it).append("\n</previous>\n\n") }
        append("<text>\n").append(req.text).append("\n</text>")
    }

    /** Match the host app's package (Android) or bundle id to a writing context. */
    fun contextFor(appId: String?): AppRule? {
        if (appId.isNullOrBlank()) return null
        val id = appId.lowercase()
        return cfg.apps.firstOrNull { rule -> rule.match.any { id.startsWith(it.lowercase()) } }
    }
}
