package app.keyflow.core

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PromptTest {
    private val pb = PromptBuilder(PromptConfig.fromResources())
    private fun req(mode: Mode) = TransformRequest(
        mode = mode, text = "i has a apple", language = "English", fallbackLanguage = "Polish",
        translateTarget = "Turkish", context = "a personal chat app (casual and conversational)",
        style = "professional", dictionary = listOf("Keyflow"),
    )

    @Test fun fixIsMinimalAndContextual() {
        val s = pb.system(req(Mode.FIX))
        assertTrue("Change as little as possible" in s)
        assertTrue("personal chat app" in s && "don't force formal" in s)
        assertTrue("Detected language: English. Answer in English." in s)
        assertTrue("lean professional" in s)
        assertTrue("Keyflow" in s)
    }

    @Test fun translateUsesTargetAndSkipsToneAndLanguage() {
        val s = pb.system(req(Mode.TRANSLATE))
        assertTrue("translate the text into Turkish" in s)
        assertFalse("Detected language" in s)
        assertFalse("lean professional" in s)
    }

    @Test fun fallbackLanguageOnlyWhenUnsure() {
        val s = pb.system(req(Mode.FIX).copy(language = null))
        assertTrue("assume Polish" in s)
    }

    @Test fun userMessageFencesTextAndPrevious() {
        val u = pb.user(req(Mode.IMPROVE).copy(avoid = "I have an apple."))
        assertTrue(u.startsWith("Previous suggestion"))
        assertTrue(u.endsWith("<text>\ni has a apple\n</text>"))
        assertTrue("alternative" in pb.system(req(Mode.IMPROVE).copy(avoid = "x")))
    }

    @Test fun appContext() {
        assertEquals("Chat", pb.contextFor("com.whatsapp")?.label)
        assertEquals("Email", pb.contextFor("com.google.android.gm")?.label)
        assertEquals("Work chat", pb.contextFor("com.Slack")?.label)
        assertNull(pb.contextFor("com.example.notes"))
    }
}

class SseTest {
    @Test fun parsesFramesAndIgnoresThinking() {
        val p = SseParser()
        val got = StringBuilder()
        """
event: message_start
data: {"type":"message_start","message":{}}

event: content_block_delta
data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":""}}

data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Zażółć "}}

data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"gęślą ✦"}}

data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}

""".trimStart().lines().forEach { l -> p.line(l).forEach { if (it is SseParser.Event.Delta) got.append(it.text) } }
        assertEquals("Zażółć gęślą ✦", got.toString())
        assertEquals("end_turn", p.stopReason)
    }

    @Test fun fallbackResets() {
        val p = SseParser()
        p.line("""data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"partial"}}"""); p.line("")
        p.line("""data: {"type":"content_block_start","content_block":{"type":"fallback"}}""")
        assertEquals(listOf<SseParser.Event>(SseParser.Event.Reset), p.line(""))
        p.line("""data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Final"}}"""); p.line("")
        assertEquals("Final", p.text.toString())
    }
}

class ClientTest {
    private val pb = PromptBuilder(PromptConfig.fromResources())

    private fun sse(vararg chunks: String, stop: String = "end_turn") = buildString {
        chunks.forEach { append("data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"$it\"}}\n\n") }
        append("data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"$stop\"}}\n\n")
    }

    @Test fun streamsAndSendsCorrectRequest() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("content-type", "text/event-stream").setBody(sse("\\\"I have", " an apple.\\\"")))
            val client = ClaudeClient("sk-test", prompts = pb, endpoint = server.url("/v1/messages").toString())
            val deltas = mutableListOf<String>()
            val out = client.transform(TransformRequest(Mode.FIX, " i has a apple\n")) { if (it is SseParser.Event.Delta) deltas += it.text }
            assertEquals(" I have an apple.\n", out) // quotes stripped, whitespace kept
            assertEquals(2, deltas.size)

            val r = server.takeRequest()
            assertEquals("sk-test", r.getHeader("x-api-key"))
            assertEquals("2026-10-21", r.getHeader("anthropic-version"))
            assertEquals("server-side-fallback-2026-07-01", r.getHeader("anthropic-beta"))
            val body = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
            assertEquals("claude-opus-5-5", body["model"]!!.jsonPrimitive.content)
            assertEquals("low", body["output_config"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
            assertEquals("default", body["fallbacks"]!!.jsonPrimitive.content)
            assertNull(body["thinking"]); assertNull(body["temperature"])
        }
    }

    @Test fun haikuHasNoFallbacks() {
        val c = ClaudeClient("k", model = "claude-haiku-5-5", prompts = pb)
        assertFalse("fallbacks" in c.requestBody(TransformRequest(Mode.FIX, "x")))
    }

    @Test fun errorsAndRefusals() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
            server.enqueue(MockResponse().setBody(sse("partial", stop = "refusal")))
            val c = ClaudeClient("bad", prompts = pb, endpoint = server.url("/").toString())
            assertFailsWith<AiException.Unauthorized> { c.transform(TransformRequest(Mode.FIX, "a")) }
            assertFailsWith<AiException.Refused> { c.transform(TransformRequest(Mode.FIX, "a")) }
        }
        assertFailsWith<AiException.MissingKey> { ClaudeClient("", prompts = pb).transform(TransformRequest(Mode.FIX, "a")) }
    }
}

class DiffTest {
    @Test fun acceptAllGivesSuggestionRejectAllGivesOriginal() {
        val o = "i has a apple and  two banana."
        val s = "I have an apple and two bananas."
        val segs = WordDiff.segments(o, s)
        assertEquals(s, WordDiff.resolve(segs))
        segs.filterIsInstance<Segment.Change>().forEach { it.accepted = false }
        assertEquals(o, WordDiff.resolve(segs))
    }

    @Test fun individualToggle() {
        val segs = WordDiff.segments("Teh cat sat on teh mat", "The cat sat on the mat")
        assertEquals(2, WordDiff.changeCount(segs))
        (segs.first { it is Segment.Change } as Segment.Change).accepted = false
        assertEquals("Teh cat sat on the mat", WordDiff.resolve(segs))
    }

    @Test fun unchangedAndPolish() {
        assertEquals(0, WordDiff.changeCount(WordDiff.segments("All good.", "All good.")))
        val s = "Dzień dobry, jak się masz?"
        assertEquals(s, WordDiff.resolve(WordDiff.segments("Dzien dobry, jak sie masz?", s)))
    }
}

class CleanerTest {
    @Test fun wrappers() {
        assertEquals("Hi there.", OutputCleaner.clean("hi there", "\"Hi there.\""))
        assertEquals("\"Quoted.\"", OutputCleaner.clean("\"quoted\"", "\"Quoted.\""))
        assertEquals("A b.", OutputCleaner.clean("a b", "```\nA b.\n```"))
    }
}
