package app.keyflow.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.keyflow.Prefs
import app.keyflow.core.AiException
import app.keyflow.core.ClaudeClient
import app.keyflow.core.Mode
import app.keyflow.core.PromptBuilder
import app.keyflow.core.PromptConfig
import app.keyflow.core.Segment
import app.keyflow.core.SseParser
import app.keyflow.core.TransformRequest
import app.keyflow.core.WordDiff
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Keyflow keyboard: a normal QWERTY keyboard with an AI bar on top.
 * Text is read from the field only when the user taps an AI action.
 */
open class KeyflowIme : InputMethodService(), KeyboardView.Listener {

    companion object {
        /** Tests point the keyboard at a mock server. */
        @JvmStatic internal var endpointOverride: String? = null
    }

    private lateinit var prefs: Prefs
    private val prompts by lazy { PromptBuilder(PromptConfig.fromResources()) }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var palette: Palette
    private lateinit var bar: AiBar
    private lateinit var keyboard: KeyboardView
    private lateinit var result: ResultPanel

    // --- state for the current field ---
    private var aiBlockedReason: String? = null
    private var contextLabel: String? = null
    private var contextDescription: String? = null

    // --- state for the current AI run ---
    private data class Captured(val text: String, val start: Int, val end: Int, val before: Int, val after: Int, val selection: Boolean)
    private var captured: Captured? = null
    private var language: String? = null
    private var mode: Mode = Mode.FIX
    private var segments: List<Segment> = emptyList()
    private var resultText = ""
    private var showDiff = true
    private var client: ClaudeClient? = null
    private var runId = 0
    private var barMenu: String? = null
    private var undo: Triple<Int, String, String>? = null // start, inserted, original

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
    }

    override fun onCreateInputView(): View {
        palette = Palette.of(this)
        bar = AiBar(this, palette).apply { onItem = ::onBarItem }
        keyboard = KeyboardView(this, palette, this)
        result = ResultPanel(this, palette).apply {
            visibility = View.GONE
            onClose = ::closeResult
            onReplace = ::replace
            onAlternative = { if (resultText.isEmpty()) run(mode) else run(mode, alternativeTo = resultText) }
            onCopy = ::copyResult
            onToggleView = { showDiff = !showDiff; renderResult() }
            onSegmentToggled = ::renderResult
        }
        val stack = FrameLayout(this).apply {
            addView(keyboard, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(result, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dpi(44f)))
            addView(stack, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val p = Palette.of(this)
        if (p != palette) { palette = p; keyboard.setPalette(p); bar.applyPalette(p); result.applyPalette(p) }
        keyboard.haptics = prefs.haptics
        if (!restarting) keyboard.setLayer(if (isNumeric(info)) Layouts.SYMBOLS else Layouts.LETTERS)
        keyboard.enterLabel = enterLabel(info)
        aiBlockedReason = when {
            isSecure(info) -> "Private field. Keyflow AI is off here."
            info.packageName != null && info.packageName in prefs.excludedApps -> "Keyflow AI is off in this app."
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0 -> "Incognito field. Keyflow AI is off here."
            else -> null
        }
        val rule = if (prefs.shareAppContext) prompts.contextFor(info.packageName) else null
        contextLabel = rule?.label
        contextDescription = rule?.description
        closeResult()
        updateShift()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        cancelRun()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        updateShift()
    }

    // ------------------------------------------------------------------ typing

    override fun onText(text: String) { currentInputConnection?.commitText(text, 1); clearUndo() }
    override fun onSpace() = onText(" ")
    override fun onShiftChanged() = Unit

    override fun onBackspace() {
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) ic.commitText("", 1)
        else {
            // Delete a whole surrogate pair / emoji, not half of it.
            val before = ic.getTextBeforeCursor(2, 0)
            val n = if (before != null && before.length == 2 && Character.isSurrogatePair(before[0], before[1])) 2 else 1
            ic.deleteSurroundingText(n, 0)
        }
        clearUndo()
    }

    override fun onEnter() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
            action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) ic.performEditorAction(action) else ic.commitText("\n", 1)
    }

    override fun onGlobe() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && shouldOfferSwitchingToNextInputMethod()) switchToNextInputMethod(false)
        else (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }

    private fun updateShift() {
        if (!::keyboard.isInitialized || keyboard.shift == KeyboardView.ShiftState.LOCKED) return
        val info = currentInputEditorInfo ?: return
        val caps = currentInputConnection?.getCursorCapsMode(info.inputType) ?: 0
        keyboard.shift = if (caps != 0 && keyboard.layer == Layouts.LETTERS) KeyboardView.ShiftState.ON else KeyboardView.ShiftState.OFF
    }

    private fun isSecure(info: EditorInfo): Boolean {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val v = info.inputType and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            (cls == InputType.TYPE_CLASS_NUMBER && v == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun isNumeric(info: EditorInfo): Boolean {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
    }

    private fun enterLabel(info: EditorInfo): String =
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) "↵"
        else when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            else -> "↵"
        }

    // ------------------------------------------------------------------ AI bar

    private fun showMainBar() {
        barMenu = null
        aiBlockedReason?.let { bar.showNotice(it); return }
        // The ✦ action is configurable (Fix or Improve); the other one follows it.
        val spark = Mode.fromId(prefs.sparkMode) ?: Mode.FIX
        val other = if (spark == Mode.FIX) Mode.IMPROVE else Mode.FIX
        val items = mutableListOf(
            AiBar.Item(spark.id, "✦ ${spark.label}", primary = true),
            AiBar.Item(other.id, other.label),
            AiBar.Item("menu:tone", "Tone ▾"),
            AiBar.Item("shorten", "Shorten"),
            AiBar.Item("menu:translate", "Translate ▾"),
        )
        if (undo != null) items.add(0, AiBar.Item("undo", "↶ Undo", active = true))
        bar.showItems(items)
    }

    private fun onBarItem(id: String) {
        when {
            id == "undo" -> undoReplace()
            id == "back" -> showMainBar()
            id == "menu:tone" -> {
                barMenu = "tone"
                bar.showItems(listOf(AiBar.Item("back", "‹")) + Mode.TONES.map { AiBar.Item(it.id, it.label) })
            }
            id == "menu:translate" -> {
                barMenu = "translate"
                val current = prefs.translateTarget
                bar.showItems(listOf(AiBar.Item("back", "‹")) +
                    (listOf(current) + Prefs.LANGUAGES.filter { it != current }).map { AiBar.Item("lang:$it", it, active = it == current) })
            }
            id.startsWith("lang:") -> { prefs.translateTarget = id.removePrefix("lang:"); run(Mode.TRANSLATE) }
            else -> Mode.fromId(id)?.let { run(it) }
        }
    }

    // ------------------------------------------------------------------ capture / replace

    /** The selection if there is one, otherwise the whole field. */
    private fun capture(): Captured? {
        val ic = currentInputConnection ?: return null
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 20_000 }, 0)
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) {
            if (et != null && et.selectionStart >= 0) {
                val s = et.startOffset + minOf(et.selectionStart, et.selectionEnd)
                return Captured(sel.toString(), s, s + sel.length, 0, 0, true)
            }
            return Captured(sel.toString(), -1, -1, 0, 0, true)
        }
        if (et?.text != null && et.partialStartOffset < 0) {
            val text = et.text.toString()
            return Captured(text, et.startOffset, et.startOffset + text.length, 0, 0, false)
        }
        // Fallback for editors that don't support extracted text.
        val before = ic.getTextBeforeCursor(10_000, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(10_000, 0)?.toString().orEmpty()
        return Captured(before + after, -1, -1, before.length, after.length, false)
    }

    private fun replace() {
        val c = captured ?: return
        val text = if (showDiff) WordDiff.resolve(segments) else resultText
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        when {
            c.start >= 0 -> { ic.setSelection(c.start, c.end); ic.commitText(text, 1) }
            c.selection -> ic.commitText(text, 1)
            else -> { ic.deleteSurroundingText(c.before, c.after); ic.commitText(text, 1) }
        }
        ic.endBatchEdit()
        prefs.recordReplacement(c.text.split(Regex("\\s+")).count { it.isNotBlank() })
        undo = if (c.start >= 0) Triple(c.start, text, c.text) else null
        main.postDelayed({ clearUndo() }, 8_000)
        closeResult()
    }

    private fun undoReplace() {
        val (start, inserted, original) = undo ?: return
        currentInputConnection?.apply {
            beginBatchEdit(); setSelection(start, start + inserted.length); commitText(original, 1); endBatchEdit()
        }
        clearUndo()
    }

    private fun clearUndo() {
        if (undo == null) return
        undo = null
        if (::bar.isInitialized && barMenu == null && result.visibility != View.VISIBLE) showMainBar()
    }

    private fun copyResult() {
        val text = if (showDiff) WordDiff.resolve(segments) else resultText
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Keyflow", text))
        closeResult()
    }

    // ------------------------------------------------------------------ AI run

    private fun chips(): String = listOfNotNull(contextLabel, language).joinToString("  ·  ")

    private fun run(m: Mode, alternativeTo: String? = null) {
        if (aiBlockedReason != null) return
        val key = prefs.apiKey
        mode = m
        if (alternativeTo == null) {
            captured = capture()?.takeIf { it.text.isNotBlank() }
            if (captured == null) { showMessage("Type or select some text first."); return }
            if (captured!!.text.length > 12_000) { showMessage("That's a lot of text. Select up to about 2,000 words."); return }
            language = null
        }
        val c = captured ?: return
        val id = ++runId
        cancelRun(keepId = true)
        resultText = ""; segments = emptyList()
        result.visibility = View.VISIBLE
        keyboard.visibility = View.INVISIBLE // keeps the height, so nothing jumps
        showMainBarHighlight()
        result.showStreaming(m.label, chips(), "")
        if (key.isNullOrBlank()) { result.showError(m.label, AiException.MissingKey().message!!); return }

        val cl = ClaudeClient(key, prefs.model, prompts, endpoint = endpointOverride ?: ClaudeClient.API_URL).also { client = it }
        val streamed = StringBuilder()
        worker.execute {
            if (language == null) language = detectLanguage(c.text)
            val req = TransformRequest(
                mode = m, text = c.text, language = language, fallbackLanguage = prefs.preferredLanguage,
                translateTarget = prefs.translateTarget, context = contextDescription, style = prefs.defaultStyle,
                dictionary = prefs.dictionary, avoid = alternativeTo,
            )
            try {
                val out = cl.transform(req) { ev ->
                    when (ev) {
                        is SseParser.Event.Delta -> streamed.append(ev.text)
                        SseParser.Event.Reset -> streamed.clear()
                    }
                    val snapshot = streamed.toString()
                    main.post { if (id == runId) result.showStreaming(m.label, chips(), snapshot) }
                }
                prefs.recordRun(m.id)
                main.post {
                    if (id != runId) return@post
                    resultText = out
                    segments = WordDiff.segments(c.text, out)
                    showDiff = m == Mode.FIX || WordDiff.changeRatio(c.text, segments) < 0.45
                    renderResult()
                }
            } catch (_: ClaudeClient.CancelledException) {
            } catch (e: Exception) {
                main.post { if (id == runId) result.showError(m.label, e.message ?: "Something went wrong.") }
            }
        }
    }

    private fun showMainBarHighlight() {
        if (barMenu != null) showMainBar()
    }

    private fun renderResult() = result.showResult(mode.label, chips(), segments, showDiff)

    private fun showMessage(text: String) {
        bar.showNotice(text)
        main.postDelayed({ if (barMenu == null) showMainBar() }, 2_000)
    }

    private fun cancelRun(keepId: Boolean = false) {
        if (!keepId) runId++
        client?.cancel(); client = null
    }

    private fun closeResult() {
        cancelRun()
        if (!::result.isInitialized) return
        result.visibility = View.GONE
        keyboard.visibility = View.VISIBLE
        showMainBar()
    }

    /** On-device language detection (Android 10+). Nothing is sent anywhere for this. */
    private fun detectLanguage(text: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        if (text.split(Regex("\\s+")).count { it.isNotBlank() } < 3) return null
        return runCatching {
            val tc = (getSystemService(Context.TEXT_CLASSIFICATION_SERVICE) as TextClassificationManager).textClassifier
            val res = tc.detectLanguage(TextLanguage.Request.Builder(text.take(2_000)).build())
            if (res.localeHypothesisCount == 0) return null
            val locale = res.getLocale(0)
            if (res.getConfidenceScore(locale) < 0.75f) null
            else Locale.forLanguageTag(locale.toLanguageTag()).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    override fun onDestroy() {
        cancelRun()
        worker.shutdownNow()
        super.onDestroy()
    }
}
