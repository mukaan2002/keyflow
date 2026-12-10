package app.keyflow.ime

/** What a key does. */
sealed interface KeyAction {
    data class Text(val text: String) : KeyAction
    data object Shift : KeyAction
    data object Backspace : KeyAction
    data object Enter : KeyAction
    data object Space : KeyAction
    data object Globe : KeyAction
    data class Layer(val layer: Int) : KeyAction
}

data class KeySpec(
    val label: String,
    val action: KeyAction,
    val weight: Float = 1f,
    val special: Boolean = false,
    /** Long-press alternatives (accents, punctuation). */
    val alts: List<String> = emptyList(),
)

object Layouts {
    const val LETTERS = 0
    const val SYMBOLS = 1
    const val SYMBOLS2 = 2

    /** Accents for European languages incl. Polish and Turkish, reachable by long-press. */
    private val ACCENTS = mapOf(
        "a" to "ą à á â ä æ ã å", "c" to "ç ć č", "e" to "ę è é ê ë ě", "i" to "ı ì í î ï",
        "l" to "ł", "n" to "ñ ń ň", "o" to "ö ó ò ô õ ø œ", "s" to "ş ś š ß", "u" to "ü ú ù û ů",
        "z" to "ż ź ž", "g" to "ğ", "y" to "ý ÿ", "r" to "ř", "d" to "ď", "t" to "ť",
    )

    private fun letter(c: String) = KeySpec(c, KeyAction.Text(c), alts = ACCENTS[c]?.split(" ").orEmpty())
    private fun sym(c: String, alts: String = "") = KeySpec(c, KeyAction.Text(c), alts = if (alts.isEmpty()) emptyList() else alts.split(" "))

    private fun bottomRow(layerKey: KeySpec) = listOf(
        layerKey,
        KeySpec("🌐", KeyAction.Globe, 1f, special = true),
        sym(",", ", ; :"),
        KeySpec("", KeyAction.Space, 4.5f),
        sym(".", ". ? ! ' \" - … @"),
        KeySpec("↵", KeyAction.Enter, 1.5f, special = true),
    )

    fun layer(id: Int): List<List<KeySpec>> = when (id) {
        SYMBOLS -> listOf(
            "1 2 3 4 5 6 7 8 9 0".split(" ").map { sym(it) },
            listOf(sym("@"), sym("#"), sym("€", "€ $ £ ¥ ₺ zł"), sym("%", "% ‰"), sym("&"), sym("-", "- – — _"), sym("+", "+ ±"), sym("("), sym(")")),
            listOf(KeySpec("=\\<", KeyAction.Layer(SYMBOLS2), 1.5f, special = true), sym("*"), sym("\"", "\" „ “ ” « »"), sym("'", "' ‘ ’"), sym(":"), sym(";"), sym("!", "! ¡"), sym("?", "? ¿"), KeySpec("⌫", KeyAction.Backspace, 1.5f, special = true)),
            bottomRow(KeySpec("ABC", KeyAction.Layer(LETTERS), 1.5f, special = true)),
        )
        SYMBOLS2 -> listOf(
            "~ ` | • √ π ÷ × ¶ ∆".split(" ").map { sym(it) },
            "£ ¥ $ ^ ° = { } \\".split(" ").map { sym(it) },
            listOf(KeySpec("?123", KeyAction.Layer(SYMBOLS), 1.5f, special = true), sym("©"), sym("®"), sym("™"), sym("✓"), sym("["), sym("]"), sym("<"), sym(">"), KeySpec("⌫", KeyAction.Backspace, 1.5f, special = true)),
            bottomRow(KeySpec("ABC", KeyAction.Layer(LETTERS), 1.5f, special = true)),
        )
        else -> listOf(
            "q w e r t y u i o p".split(" ").map { letter(it) },
            listOf(KeySpec("", KeyAction.Text(""), 0.5f)) + "a s d f g h j k l".split(" ").map { letter(it) } + listOf(KeySpec("", KeyAction.Text(""), 0.5f)),
            listOf(KeySpec("⇧", KeyAction.Shift, 1.5f, special = true)) + "z x c v b n m".split(" ").map { letter(it) } + listOf(KeySpec("⌫", KeyAction.Backspace, 1.5f, special = true)),
            bottomRow(KeySpec("?123", KeyAction.Layer(SYMBOLS), 1.5f, special = true)),
        )
    }
}
