package app.keyflow.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/**
 * A lightweight QWERTY keyboard drawn on one canvas (fast, no view per key).
 * Supports shift / caps lock, two symbol layers, long-press accents,
 * backspace auto-repeat and two-thumb typing.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private var palette: Palette, private val listener: Listener) : View(context) {

    interface Listener {
        fun onText(text: String)
        fun onBackspace()
        fun onEnter()
        fun onSpace()
        fun onGlobe()
        fun onShiftChanged()
    }

    enum class ShiftState { OFF, ON, LOCKED }

    var shift = ShiftState.OFF
        set(v) { field = v; invalidate() }
    var layer = Layouts.LETTERS
        private set
    var enterLabel = "↵"
        set(v) { field = v; invalidate() }
    var haptics = true

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private data class Key(val spec: KeySpec, val rect: RectF)
    private var keys = listOf<Key>()

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private val rowHeight = dp(54f)
    private val vGap = dp(8f)
    private val hGap = dp(5f)
    private val pad = dp(4f)
    private val radius = dp(7f)

    // touch state
    private val pressed = mutableMapOf<Int, Key>()   // pointerId -> key
    private val handler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null
    private var longPressRunnable: Runnable? = null
    private var popup: Popup? = null
    private var lastShiftTap = 0L
    private var lastSpaceTap = 0L

    private class Popup(val key: Key, val options: List<String>, val rects: List<RectF>, var selected: Int)

    fun setPalette(p: Palette) { palette = p; invalidate() }

    fun setLayer(id: Int) {
        layer = id
        layoutKeys(width)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (pad * 2 + rowHeight * 4 + vGap * 3).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutKeys(w)

    private fun layoutKeys(w: Int) {
        if (w == 0) return
        val rows = Layouts.layer(layer)
        val out = mutableListOf<Key>()
        rows.forEachIndexed { r, row ->
            val total = row.sumOf { it.weight.toDouble() }.toFloat()
            val unit = (w - pad * 2 - hGap * (row.size - 1)) / total
            var x = pad
            val top = pad + r * (rowHeight + vGap)
            row.forEach { spec ->
                val kw = unit * spec.weight
                out += Key(spec, RectF(x, top, x + kw, top + rowHeight))
                x += kw + hGap
            }
        }
        keys = out
    }

    private fun isSpacer(k: KeySpec) = k.label.isEmpty() && k.action == KeyAction.Text("")

    private fun displayLabel(spec: KeySpec): String = when (spec.action) {
        is KeyAction.Text -> if (layer == Layouts.LETTERS && shift != ShiftState.OFF) spec.label.uppercase() else spec.label
        KeyAction.Enter -> enterLabel
        KeyAction.Shift -> if (shift == ShiftState.LOCKED) "⇪" else "⇧"
        else -> spec.label
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        shadowPaint.color = if (palette.dark) 0xFF0E0E10.toInt() else 0xFFA9ABB3.toInt()
        for (k in keys) {
            if (isSpacer(k.spec)) continue
            val isPressed = pressed.values.any { it === k }
            val shiftActive = k.spec.action == KeyAction.Shift && shift != ShiftState.OFF
            keyPaint.color = when {
                isPressed -> palette.keyPressed
                shiftActive -> palette.accentSoft
                k.spec.action == KeyAction.Enter -> palette.accent
                k.spec.special -> palette.special
                else -> palette.key
            }
            canvas.drawRoundRect(k.rect.left, k.rect.top + dp(1f), k.rect.right, k.rect.bottom + dp(1f), radius, radius, shadowPaint)
            canvas.drawRoundRect(k.rect, radius, radius, keyPaint)

            val label = displayLabel(k.spec)
            val letter = k.spec.action is KeyAction.Text && label.length == 1
            labelPaint.textSize = if (letter) dp(22f) else dp(16f)
            labelPaint.typeface = if (letter) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
            labelPaint.color = when {
                k.spec.action == KeyAction.Enter -> 0xFFFFFFFF.toInt()
                shiftActive -> palette.accentText
                else -> palette.text
            }
            val y = k.rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2
            canvas.drawText(label, k.rect.centerX(), y, labelPaint)
            if (k.spec.alts.isNotEmpty() && layer == Layouts.LETTERS && letter) {
                hintPaint.textSize = dp(9f); hintPaint.color = palette.textMuted
                canvas.drawText("•", k.rect.right - dp(7f), k.rect.top + dp(11f), hintPaint)
            }
        }
        popup?.let { drawPopup(canvas, it) }
    }

    private fun drawPopup(canvas: Canvas, p: Popup) {
        val first = p.rects.first(); val last = p.rects.last()
        val bg = RectF(first.left - dp(4f), first.top - dp(4f), last.right + dp(4f), last.bottom + dp(4f))
        keyPaint.color = palette.popup
        canvas.drawRoundRect(bg.left, bg.top + dp(2f), bg.right, bg.bottom + dp(2f), radius * 1.4f, radius * 1.4f, shadowPaint)
        canvas.drawRoundRect(bg, radius * 1.4f, radius * 1.4f, keyPaint)
        p.options.forEachIndexed { i, s ->
            val r = p.rects[i]
            if (i == p.selected) { keyPaint.color = palette.accent; canvas.drawRoundRect(r, radius, radius, keyPaint) }
            labelPaint.textSize = dp(22f); labelPaint.typeface = Typeface.DEFAULT
            labelPaint.color = if (i == p.selected) 0xFFFFFFFF.toInt() else palette.text
            val text = if (shift != ShiftState.OFF && layer == Layouts.LETTERS) s.uppercase() else s
            canvas.drawText(text, r.centerX(), r.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2, labelPaint)
        }
    }

    private fun keyAt(x: Float, y: Float): Key? =
        keys.firstOrNull { !isSpacer(it.spec) && it.rect.contains(x, y) }
            ?: keys.filter { !isSpacer(it.spec) }.minByOrNull {
                val dx = maxOf(it.rect.left - x, 0f, x - it.rect.right)
                val dy = maxOf(it.rect.top - y, 0f, y - it.rect.bottom)
                dx * dx + dy * dy
            }?.takeIf { y >= 0 }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val idx = e.actionIndex
        val pid = e.getPointerId(idx)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Two-thumb typing: a new finger commits whatever the other finger was on.
                if (popup == null) pressed.keys.filter { it != pid }.forEach { other -> release(other) }
                val k = keyAt(e.getX(idx), e.getY(idx)) ?: return true
                pressed[pid] = k
                if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onPress(k)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                popup?.let { p ->
                    val pi = e.findPointerIndex(pressed.entries.firstOrNull { it.value === p.key }?.key ?: return true)
                    if (pi >= 0) {
                        val x = e.getX(pi)
                        val sel = p.rects.indexOfFirst { x >= it.left - hGap / 2 && x <= it.right + hGap / 2 }
                        if (sel >= 0 && sel != p.selected) { p.selected = sel; invalidate() }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> { release(pid); invalidate() }
            MotionEvent.ACTION_CANCEL -> { cancelTimers(); pressed.clear(); popup = null; invalidate() }
        }
        return true
    }

    private fun onPress(k: Key) {
        cancelTimers()
        when (k.spec.action) {
            KeyAction.Backspace -> {
                listener.onBackspace()
                val r = object : Runnable {
                    var count = 0
                    override fun run() {
                        listener.onBackspace(); count++
                        handler.postDelayed(this, if (count > 15) 30L else 60L)
                    }
                }
                repeatRunnable = r
                handler.postDelayed(r, 400)
            }
            else -> if (k.spec.alts.isNotEmpty()) {
                val lp = Runnable { showPopup(k) }
                longPressRunnable = lp
                handler.postDelayed(lp, 350)
            }
        }
    }

    private fun showPopup(k: Key) {
        val options = listOf(k.spec.label) + k.spec.alts
        val w = k.rect.width().coerceAtLeast(dp(34f))
        val total = options.size * w + (options.size - 1) * dp(2f)
        var left = (k.rect.centerX() - w / 2).coerceIn(pad, width - pad - total)
        val top = (k.rect.top - rowHeight - dp(6f)).coerceAtLeast(dp(2f))
        val rects = options.map { RectF(left, top, left + w, top + rowHeight).also { left += w + dp(2f) } }
        popup = Popup(k, options, rects, if (options.size > 1) 1 else 0)
        if (haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun cancelTimers() {
        repeatRunnable?.let { handler.removeCallbacks(it) }; repeatRunnable = null
        longPressRunnable?.let { handler.removeCallbacks(it) }; longPressRunnable = null
    }

    private fun release(pid: Int) {
        val k = pressed.remove(pid) ?: return
        cancelTimers()
        popup?.let { p ->
            if (p.key === k) {
                popup = null
                commitText(p.options[p.selected])
                return
            }
        }
        when (val a = k.spec.action) {
            is KeyAction.Text -> commitText(a.text)
            KeyAction.Backspace -> Unit // already handled on press
            KeyAction.Enter -> listener.onEnter()
            KeyAction.Space -> {
                val now = System.currentTimeMillis()
                // Double space types ". " like most phone keyboards.
                if (now - lastSpaceTap < 350) { listener.onBackspace(); listener.onText(". "); lastSpaceTap = 0 }
                else { listener.onSpace(); lastSpaceTap = now }
            }
            KeyAction.Globe -> listener.onGlobe()
            KeyAction.Shift -> {
                val now = System.currentTimeMillis()
                shift = when {
                    shift == ShiftState.LOCKED -> ShiftState.OFF
                    now - lastShiftTap < 300 -> ShiftState.LOCKED
                    shift == ShiftState.ON -> ShiftState.OFF
                    else -> ShiftState.ON
                }
                lastShiftTap = now
                listener.onShiftChanged()
            }
            is KeyAction.Layer -> setLayer(a.layer)
        }
    }

    private fun commitText(t: String) {
        if (t.isEmpty()) return
        val out = if (layer == Layouts.LETTERS && shift != ShiftState.OFF) t.uppercase() else t
        listener.onText(out)
        if (shift == ShiftState.ON) shift = ShiftState.OFF
        lastSpaceTap = 0
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelTimers()
    }
}
