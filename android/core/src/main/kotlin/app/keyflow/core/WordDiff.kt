package app.keyflow.core

/** A run of unchanged text, or one edit the user can keep or revert. */
sealed interface Segment {
    data class Same(val text: String) : Segment
    data class Change(val id: Int, val removed: String, val added: String, var accepted: Boolean = true) : Segment
}

object WordDiff {
    private val TOKEN = Regex("""\s+|[\p{L}\p{N}'’_-]+|[^\s\p{L}\p{N}]""")

    fun tokenize(s: String): List<String> = TOKEN.findAll(s).map { it.value }.toList()

    /** Word-level diff grouped into toggleable changes. Falls back to one big change for very long texts. */
    fun segments(original: String, suggestion: String): List<Segment> {
        val a = tokenize(original)
        val b = tokenize(suggestion)
        if (a.size.toLong() * b.size > 4_000_000L) {
            return if (original == suggestion) listOf(Segment.Same(original)) else listOf(Segment.Change(0, original, suggestion))
        }
        // LCS table
        val n = a.size; val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])

        val out = mutableListOf<Segment>()
        var id = 0
        val rem = StringBuilder(); val add = StringBuilder()
        fun flush() {
            if (rem.isNotEmpty() || add.isNotEmpty()) out += Segment.Change(id++, rem.toString(), add.toString())
            rem.clear(); add.clear()
        }
        fun same(t: String) {
            // A single space between two edits joins them into one change.
            val last = out.lastOrNull()
            if ((rem.isNotEmpty() || add.isNotEmpty()) && t.isBlank() && t.length <= 2) {
                rem.append(t); add.append(t); return
            }
            flush()
            if (last is Segment.Same && out.last() === last) out[out.size - 1] = Segment.Same(last.text + t) else out += Segment.Same(t)
        }
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { same(a[i]); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> rem.append(a[i++])
                else -> add.append(b[j++])
            }
        }
        while (i < n) rem.append(a[i++])
        while (j < m) add.append(b[j++])
        flush()
        return out
    }

    fun resolve(segs: List<Segment>): String = buildString {
        segs.forEach { s -> append(if (s is Segment.Same) s.text else (s as Segment.Change).let { if (it.accepted) it.added else it.removed }) }
    }

    fun changeCount(segs: List<Segment>) = segs.count { it is Segment.Change }

    fun changeRatio(original: String, segs: List<Segment>): Double {
        val removed = segs.sumOf { (it as? Segment.Change)?.removed?.length ?: 0 }
        return if (original.isEmpty()) 1.0 else removed.toDouble() / original.length
    }
}
