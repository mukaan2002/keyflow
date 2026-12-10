package app.keyflow

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.TextView
import app.keyflow.ime.KeyflowIme
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The keyboard's real code path, with a real EditText on the other end and a mock Claude server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ImeFlowTest {

    class TestIme : KeyflowIme() {
        var ic: InputConnection? = null
        var ei: EditorInfo? = null
        override fun getCurrentInputConnection() = ic
        override fun getCurrentInputEditorInfo() = ei
    }

    private lateinit var server: MockWebServer
    private lateinit var edit: EditText
    private lateinit var ime: TestIme
    private lateinit var root: View

    private fun sse(vararg chunks: String) = buildString {
        chunks.forEach { append("data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"$it\"}}\n\n") }
        append("data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n")
    }

    private fun setup(text: String, pkg: String, inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE) {
        server = MockWebServer().also { it.start() }
        KeyflowIme.endpointOverride = server.url("/v1/messages").toString()
        Prefs.cryptoOverride = object : Prefs.Crypto {
            override fun encrypt(plain: String) = plain
            override fun decrypt(stored: String) = stored
        }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        edit = EditText(activity).apply { setText(text); this.inputType = inputType }
        activity.setContentView(edit)
        val ei = EditorInfo().apply { packageName = pkg }
        val ic = edit.onCreateInputConnection(ei)
        ei.packageName = pkg
        ime = Robolectric.buildService(TestIme::class.java).create().get()
        ime.ic = ic; ime.ei = ei
        Prefs(ime).apiKey = "sk-test"
        root = ime.onCreateInputView()
        ime.onStartInputView(ei, false)
        layout()
    }

    private fun layout() {
        val w = 1233 // 411dp at xxhdpi
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        root.layout(0, 0, w, root.measuredHeight)
    }

    private fun snapshot(name: String) {
        if (System.getProperty("robolectric.graphicsMode") != "NATIVE") return
        layout()
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Visible views only (the input view isn't attached to a window here, so isShown can't be used). */
    private fun views(v: View = root): List<View> =
        if (v.visibility != View.VISIBLE) emptyList()
        else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun tap(label: String) = views().filterIsInstance<TextView>().firstOrNull { it.text.toString() == label }
        ?.performClick() ?: throw AssertionError("no '$label'; visible: ${visibleText()}")
    private fun visibleText() = views().filterIsInstance<TextView>().joinToString(" | ") { it.text.toString() }

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(25)
        }
        throw AssertionError("timed out; visible: ${visibleText()}")
    }

    @After fun tearDown() { server.shutdown(); KeyflowIme.endpointOverride = null; Prefs.cryptoOverride = null }

    @Test fun fixReplacesTheWholeFieldInPlace() {
        setup("i has a apple and teh weather is nice", "com.whatsapp")
        snapshot("1-keyboard")
        server.enqueue(MockResponse().setHeader("content-type", "text/event-stream").setBody(sse("I have an apple", " and the weather is nice.")))

        tap("✦ Fix")
        waitFor { "Replace" in visibleText() && "change" in visibleText() }
        snapshot("2-suggestion")

        val body = server.takeRequest().body.readUtf8()
        assertTrue("app context sent", "personal chat app" in body)
        assertTrue("text sent", "i has a apple" in body)

        tap("Replace")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("I have an apple and the weather is nice.", edit.text.toString())
        assertTrue("undo offered", "↶ Undo" in visibleText())
        snapshot("3-after-replace")

        tap("↶ Undo")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("i has a apple and teh weather is nice", edit.text.toString())
    }

    @Test fun onlyTheSelectionIsRewritten() {
        setup("Hello team. i has a apple. Bye", "com.google.android.gm")
        edit.setSelection(12, 26) // "i has a apple."
        server.enqueue(MockResponse().setBody(sse("I have an apple.")))
        tap("✦ Fix")
        waitFor { "Replace" in visibleText() && "change" in visibleText() }
        assertTrue("email context", "an email" in server.takeRequest().body.readUtf8())
        tap("Replace")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Hello team. I have an apple. Bye", edit.text.toString())
    }

    @Test fun rejectingAChangeKeepsTheOriginalWord() {
        setup("Teh cat sat on teh mat", "com.example")
        server.enqueue(MockResponse().setBody(sse("The cat sat on the mat")))
        tap("✦ Fix")
        waitFor { "2 changes" in visibleText() }
        // Tap the first change's span: emulate by toggling through the panel API.
        val body = views().filterIsInstance<TextView>().firstOrNull { it.text.toString().startsWith("Teh The") } ?: throw AssertionError(visibleText())
        val span = (body.text as android.text.Spanned).getSpans(0, 1, android.text.style.ClickableSpan::class.java).first()
        span.onClick(body)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("1 of 2 changes" in visibleText())
        tap("Replace")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Teh cat sat on the mat", edit.text.toString())
    }

    @Test fun passwordFieldsTurnAiOff() {
        setup("secret", "com.example", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertTrue("Private field" in visibleText())
        assertTrue("no AI button", "✦ Fix" !in visibleText())
        assertEquals(0, server.requestCount)
    }

    @Test fun typingCommitsText() {
        setup("", "com.example")
        ime.onText("H"); ime.onText("i"); ime.onSpace(); ime.onBackspace()
        assertEquals("Hi", edit.text.toString())
    }

    @Test fun toneAndTranslateMenus() {
        setup("hey can u send it", "com.slack")
        tap("Tone ▾")
        assertTrue("Professional" in visibleText() && "Academic" in visibleText())
        snapshot("4-tone-row")
        server.enqueue(MockResponse().setBody(sse("Could you please send it?")))
        tap("Professional")
        waitFor { "Replace" in visibleText() && "Could you please send it?" in visibleText().replace(" ", " ") || "change" in visibleText() }
        val req = server.takeRequest().body.readUtf8()
        assertTrue("professional" in req && "workplace chat" in req)
        snapshot("5-professional")
    }
}
