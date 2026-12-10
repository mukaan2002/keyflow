package app.keyflow.core

object OutputCleaner {
    /** Strip wrappers the model sometimes adds and keep the original's surrounding whitespace. */
    fun clean(original: String, output: String): String {
        var s = output.trim()
        val o = original.trim()
        if (s.startsWith("```") && s.endsWith("```") && s.length >= 6 && !o.startsWith("```")) {
            s = s.removePrefix("```")
            val nl = s.indexOf('\n')
            if (nl >= 0 && !s.substring(0, nl).contains(' ')) s = s.substring(nl + 1)
            s = s.removeSuffix("```").trim()
        }
        for ((open, close) in listOf("\"" to "\"", "“" to "”", "<text>" to "</text>")) {
            if (s.length > open.length + close.length && s.startsWith(open) && s.endsWith(close) &&
                !(o.startsWith(open) && o.endsWith(close))
            ) s = s.substring(open.length, s.length - close.length).trim()
        }
        if (o.isEmpty()) return output
        val lead = original.substring(0, original.length - original.trimStart().length)
        val trail = original.substring(original.trimEnd().length)
        return lead + s + trail
    }
}
