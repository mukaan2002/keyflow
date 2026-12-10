package app.keyflow.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.keyflow.core.Segment

internal fun Context.dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
internal fun Context.dpi(v: Float) = dp(v).toInt()

internal fun pill(ctx: Context, color: Int, radiusDp: Float = 99f, stroke: Int? = null) = GradientDrawable().apply {
    cornerRadius = ctx.dp(radiusDp)
    setColor(color)
    stroke?.let { setStroke(ctx.dpi(1f), it) }
}

/** The strip above the keys: ✦ Fix · Improve · Tone · Shorten · Translate, or a row of choices. */
@SuppressLint("ViewConstructor")
class AiBar(context: Context, private var p: Palette) : FrameLayout(context) {
    data class Item(val id: String, val label: String, val primary: Boolean = false, val active: Boolean = false)

    var onItem: (String) -> Unit = {}
    private val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true }
    private val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val notice = TextView(context).apply {
        textSize = 13f; gravity = Gravity.CENTER; visibility = GONE
        setPadding(context.dpi(12f), 0, context.dpi(12f), 0)
    }

    init {
        scroll.addView(row, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        addView(scroll, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(notice, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setPadding(context.dpi(4f), context.dpi(4f), context.dpi(4f), 0)
        applyPalette(p)
    }

    fun applyPalette(palette: Palette) { p = palette; setBackgroundColor(p.background); notice.setTextColor(p.textMuted) }

    fun showItems(items: List<Item>) {
        notice.visibility = GONE; scroll.visibility = VISIBLE
        row.removeAllViews()
        items.forEach { item ->
            val tv = TextView(context).apply {
                text = item.label
                textSize = 14.5f
                typeface = if (item.primary || item.active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (item.primary || item.active) p.accentText else p.text)
                gravity = Gravity.CENTER
                setPadding(context.dpi(12f), 0, context.dpi(12f), 0)
                background = pill(context, if (item.active || item.primary) p.accentSoft else Color.TRANSPARENT)
                setOnClickListener { onItem(item.id) }
                contentDescription = item.label
            }
            row.addView(tv, LinearLayout.LayoutParams(WRAP_CONTENT, context.dpi(36f)).apply { marginEnd = context.dpi(2f) })
        }
        scroll.scrollTo(0, 0)
    }

    fun showNotice(text: String) {
        scroll.visibility = GONE; notice.visibility = VISIBLE; notice.text = text
    }
}

/** Shown in place of the keys while Claude works and after: the suggestion with its changes, and actions. */
@SuppressLint("ViewConstructor")
class ResultPanel(context: Context, private var p: Palette) : LinearLayout(context) {
    var onReplace: () -> Unit = {}
    var onAlternative: () -> Unit = {}
    var onCopy: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onToggleView: () -> Unit = {}
    var onSegmentToggled: () -> Unit = {}

    private val title = TextView(context).apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
    private val meta = TextView(context).apply { textSize = 12f }
    private val close = TextView(context).apply {
        text = "✕"; textSize = 16f; gravity = Gravity.CENTER
        setOnClickListener { onClose() }; contentDescription = "Close"
    }
    private val body = TextView(context).apply {
        textSize = 16.5f
        setLineSpacing(0f, 1.25f)
        movementMethod = LinkMovementMethod.getInstance()
        highlightColor = Color.TRANSPARENT
    }
    private val bodyScroll = ScrollView(context).apply { addView(body) }
    private val replace = button("Replace", primary = true) { onReplace() }
    private val alternative = button("↻  Another") { onAlternative() }
    private val copy = button("Copy") { onCopy() }
    private val viewToggle = button("Clean") { onToggleView() }

    init {
        orientation = VERTICAL
        setPadding(context.dpi(14f), context.dpi(6f), context.dpi(10f), context.dpi(8f))
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(title)
            addView(meta, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = context.dpi(8f) })
            addView(close, LayoutParams(context.dpi(40f), context.dpi(36f)))
        }
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(bodyScroll, LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = context.dpi(4f); bottomMargin = context.dpi(8f) })
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(replace, LayoutParams(0, context.dpi(44f), 1.4f))
            listOf(alternative, copy, viewToggle).forEach {
                addView(it, LayoutParams(0, context.dpi(44f), 1f).apply { marginStart = context.dpi(6f) })
            }
        }
        addView(actions, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        applyPalette(p)
    }

    private fun button(label: String, primary: Boolean = false, click: () -> Unit) = TextView(context).apply {
        text = label; textSize = 14.5f; gravity = Gravity.CENTER
        typeface = if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setOnClickListener { if (isEnabled) click() }
        tag = primary
    }

    fun applyPalette(palette: Palette) {
        p = palette
        setBackgroundColor(p.background)
        title.setTextColor(p.text); meta.setTextColor(p.textMuted); close.setTextColor(p.textMuted); body.setTextColor(p.text)
        listOf(replace, alternative, copy, viewToggle).forEach { b ->
            val primary = b.tag == true
            b.background = if (primary) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF8B5CF6.toInt(), 0xFF4F8CFF.toInt())).apply { cornerRadius = context.dp(12f) }
            else pill(context, p.key, 12f)
            b.setTextColor(if (primary) Color.WHITE else p.text)
        }
    }

    private fun setActionsEnabled(done: Boolean, canReplace: Boolean, hasChanges: Boolean) {
        replace.isEnabled = canReplace; replace.alpha = if (canReplace) 1f else 0.45f
        alternative.isEnabled = done; alternative.alpha = if (done) 1f else 0.45f
        copy.isEnabled = done; copy.alpha = if (done) 1f else 0.45f
        viewToggle.visibility = if (done && hasChanges) VISIBLE else INVISIBLE
    }

    fun showStreaming(mode: String, chips: String, text: String) {
        title.text = mode; meta.text = chips
        body.text = if (text.isEmpty()) "Writing…" else "$text ▍"
        body.setTextColor(if (text.isEmpty()) p.textMuted else p.text)
        setActionsEnabled(done = false, canReplace = false, hasChanges = false)
        bodyScroll.post { bodyScroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun showError(mode: String, message: String) {
        title.text = mode; meta.text = ""
        body.text = message; body.setTextColor(p.deleted)
        setActionsEnabled(done = false, canReplace = false, hasChanges = false)
        alternative.text = "Retry"; alternative.isEnabled = true; alternative.alpha = 1f
    }

    /** Render the diff. Tap a change to keep the original there. */
    fun showResult(mode: String, chips: String, segs: List<Segment>, showDiff: Boolean) {
        alternative.text = "↻  Another"
        title.text = mode
        body.setTextColor(p.text)
        val changes = segs.filterIsInstance<Segment.Change>()
        val kept = changes.count { it.accepted }
        meta.text = listOf(chips, when {
            changes.isEmpty() -> ""
            kept == changes.size -> "${changes.size} change${if (changes.size > 1) "s" else ""}"
            else -> "$kept of ${changes.size} changes"
        }).filter { it.isNotBlank() }.joinToString("  ·  ")
        if (changes.isEmpty()) {
            body.text = "✓  Looks good. No changes needed."
            body.setTextColor(p.accentText)
        } else if (!showDiff) {
            body.text = segs.joinToString("") { if (it is Segment.Same) it.text else (it as Segment.Change).added }
        } else {
            val sb = SpannableStringBuilder()
            segs.forEach { seg ->
                when (seg) {
                    is Segment.Same -> sb.append(seg.text)
                    is Segment.Change -> {
                        val start = sb.length
                        if (seg.removed.isNotEmpty()) {
                            val s = sb.length; sb.append(seg.removed)
                            if (seg.accepted) {
                                sb.setSpan(StrikethroughSpan(), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(ForegroundColorSpan(p.deleted), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                        }
                        if (seg.added.isNotEmpty()) {
                            val s = sb.length; sb.append(seg.added)
                            if (seg.accepted) {
                                sb.setSpan(BackgroundColorSpan(p.accentSoft), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(ForegroundColorSpan(p.accentText), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            } else {
                                sb.setSpan(StrikethroughSpan(), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(ForegroundColorSpan(p.textMuted), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                        }
                        sb.setSpan(object : ClickableSpan() {
                            override fun onClick(widget: View) { seg.accepted = !seg.accepted; onSegmentToggled() }
                            override fun updateDrawState(ds: TextPaint) { /* keep our colours, no underline */ }
                        }, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            body.text = sb
        }
        viewToggle.text = if (showDiff) "Clean" else "Changes"
        setActionsEnabled(done = true, canReplace = changes.isNotEmpty() && kept > 0, hasChanges = changes.isNotEmpty())
    }
}
