package app.keyflow.core

enum class Mode(val id: String, val label: String) {
    FIX("fix", "Fix"),
    IMPROVE("improve", "Improve"),
    PROFESSIONAL("professional", "Professional"),
    CASUAL("casual", "Friendly"),
    ACADEMIC("academic", "Academic"),
    SHORTEN("shorten", "Shorten"),
    EXPAND("expand", "Expand"),
    TRANSLATE("translate", "Translate"),
    NATIVE("native", "Native speaker");

    companion object {
        fun fromId(id: String): Mode? = entries.firstOrNull { it.id == id }
        /** Shown under "Tone" in the AI bar. */
        val TONES = listOf(PROFESSIONAL, CASUAL, ACADEMIC, NATIVE, EXPAND)
    }
}

/** Everything needed to transform one piece of text. */
data class TransformRequest(
    val mode: Mode,
    val text: String,
    /** Detected language name, e.g. "Polish"; null when unsure. */
    val language: String? = null,
    /** Language to assume when detection is unsure. */
    val fallbackLanguage: String? = null,
    val translateTarget: String = "English",
    /** Where the user is writing, e.g. "a personal chat app (casual and conversational)". */
    val context: String? = null,
    /** "auto", "professional", "casual" or "academic". */
    val style: String? = null,
    val dictionary: List<String> = emptyList(),
    /** Previous suggestion the user wants an alternative to. */
    val avoid: String? = null,
)

sealed class AiException(message: String) : Exception(message) {
    class MissingKey : AiException("Add your Claude API key in the Keyflow app to start.")
    class Unauthorized : AiException("Your API key was rejected. Check it in the Keyflow app.")
    class RateLimited : AiException("Too many requests. Try again in a moment.")
    class Overloaded : AiException("Claude is busy right now. Try again in a moment.")
    class Refused : AiException("Claude declined to rewrite this text.")
    class Network(detail: String) : AiException("No connection to Claude. $detail".trim())
    class Api(detail: String) : AiException(detail)
}
