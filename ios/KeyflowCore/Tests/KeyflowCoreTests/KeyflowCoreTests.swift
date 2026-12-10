import XCTest
@testable import KeyflowCore
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Loads the real shared/prompts.json from the repo, so both platforms test the same prompts.
func loadPrompts() throws -> PromptConfig {
    let url = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().appendingPathComponent("../../../../shared/prompts.json").standardized
    return try PromptConfig.parse(Data(contentsOf: url))
}

/// Serves a canned response, in chunks, to any URLSession using it.
final class MockProtocol: URLProtocol {
    nonisolated(unsafe) static var status = 200
    nonisolated(unsafe) static var chunks: [String] = []
    nonisolated(unsafe) static var lastRequest: URLRequest?
    nonisolated(unsafe) static var lastBody: Data?

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.lastRequest = request
        Self.lastBody = request.httpBody ?? request.httpBodyStream.map { s in
            s.open(); defer { s.close() }
            var d = Data(); var buf = [UInt8](repeating: 0, count: 4096)
            while s.hasBytesAvailable { let n = s.read(&buf, maxLength: buf.count); if n <= 0 { break }; d.append(buf, count: n) }
            return d
        }
        let resp = HTTPURLResponse(url: request.url!, statusCode: Self.status, httpVersion: "HTTP/1.1",
                                   headerFields: ["content-type": Self.status == 200 ? "text/event-stream" : "application/json"])!
        client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
        for c in Self.chunks { client?.urlProtocol(self, didLoad: Data(c.utf8)) }
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

func sse(_ texts: [String], stop: String = "end_turn", fallbackAfter: Int? = nil) -> [String] {
    var out = ["event: message_start\ndata: {\"type\":\"message_start\",\"message\":{}}\n\n"]
    for (i, t) in texts.enumerated() {
        if i == fallbackAfter {
            out.append("data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"fallback\"}}\n\n")
        }
        let esc = t.replacingOccurrences(of: "\"", with: "\\\"")
        // Split each frame in two chunks to exercise line buffering.
        let frame = "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"\(esc)\"}}\n\n"
        let mid = frame.index(frame.startIndex, offsetBy: frame.count / 2)
        out += [String(frame[..<mid]), String(frame[mid...])]
    }
    out.append("data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"\(stop)\"}}\n\n")
    out.append("data: {\"type\":\"message_stop\"}\n\n")
    return out
}

final class KeyflowCoreTests: XCTestCase {
    func client(model: String = ClaudeClient.defaultModel, key: String = "sk-test") throws -> ClaudeClient {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [MockProtocol.self]
        return ClaudeClient(apiKey: key, model: model, prompts: PromptBuilder(try loadPrompts()),
                            endpoint: URL(string: "https://mock.local/v1/messages")!, configuration: cfg)
    }

    override func setUp() { MockProtocol.status = 200; MockProtocol.chunks = []; MockProtocol.lastRequest = nil }

    func testPromptsLoadAndAllModesHaveInstructions() throws {
        let cfg = try loadPrompts()
        for m in Mode.allCases { XCTAssertNotNil(cfg.modes[m.rawValue], m.rawValue) }
    }

    func testSystemPromptAddsContextStyleLanguageAndDictionary() throws {
        let p = PromptBuilder(try loadPrompts())
        let r = TransformRequest(mode: .improve, text: "hi", language: "Polish", context: "a personal chat app",
                                 style: "casual", dictionary: ["Keyflow"])
        let s = p.system(r)
        XCTAssertTrue(s.contains("a personal chat app"))
        XCTAssertTrue(s.contains("casual"))
        XCTAssertTrue(s.contains("Polish"))
        XCTAssertTrue(s.contains("Keyflow"))
        XCTAssertTrue(p.user(r).contains("<text>\nhi\n</text>"))
    }

    func testTranslateUsesTargetAndSkipsSourceLanguage() throws {
        let p = PromptBuilder(try loadPrompts())
        let s = p.system(TransformRequest(mode: .translate, text: "hi", language: "Polish", translateTarget: "Turkish"))
        XCTAssertTrue(s.contains("Turkish"))
        XCTAssertFalse(s.contains("{target}"))
    }

    func testAlternativeIncludesPreviousSuggestion() throws {
        let p = PromptBuilder(try loadPrompts())
        let u = p.user(TransformRequest(mode: .fix, text: "a", avoid: "b"))
        XCTAssertTrue(u.contains("<previous>\nb\n</previous>"))
    }

    func testAppContextMatchesBundleIds() throws {
        let p = PromptBuilder(try loadPrompts())
        XCTAssertEqual(p.context(forAppId: "net.whatsapp.WhatsApp")?.label, "Chat")
        XCTAssertEqual(p.context(forAppId: "com.slack.android")?.label, "Work chat")
        XCTAssertNil(p.context(forAppId: "com.example.unknown"))
        XCTAssertNil(p.context(forAppId: nil))
    }

    func testOutputCleanerStripsWrappersKeepsWhitespace() {
        XCTAssertEqual(OutputCleaner.clean(original: "  teh cat\n", output: "\"the cat\""), "  the cat\n")
        XCTAssertEqual(OutputCleaner.clean(original: "x", output: "```\nfixed\n```"), "fixed")
        XCTAssertEqual(OutputCleaner.clean(original: "x", output: "<text>\nfixed\n</text>"), "fixed")
    }

    func testSSEParserDeltasFallbackResetAndStopReason() {
        let p = SSEParser()
        var events: [SSEParser.Event] = []
        for l in sse(["Hel", "lo"], fallbackAfter: 1).joined().split(separator: "\n", omittingEmptySubsequences: false) {
            events += p.line(String(l))
        }
        events += p.finish()
        XCTAssertEqual(events.first, .delta("Hel"))
        XCTAssertTrue(events.contains(.reset))
        XCTAssertEqual(p.text, "lo")
        XCTAssertEqual(p.stopReason, "end_turn")
    }

    func testSSEParserError() {
        let p = SSEParser()
        _ = p.line("data: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}")
        _ = p.finish()
        XCTAssertEqual(p.error, "Overloaded")
    }

    func testClientStreamsAndSendsCorrectRequest() async throws {
        MockProtocol.chunks = sse(["The cat ", "sat."])
        final class Box: @unchecked Sendable { var deltas: [String] = [] ; let l = NSLock() }
        let box = Box()
        let out = try await client().transform(TransformRequest(mode: .fix, text: "Teh cat sat.")) { e in
            if case .delta(let t) = e { box.l.lock(); box.deltas.append(t); box.l.unlock() }
        }
        XCTAssertEqual(out, "The cat sat.")
        XCTAssertEqual(box.deltas, ["The cat ", "sat."])
        let req = try XCTUnwrap(MockProtocol.lastRequest)
        XCTAssertEqual(req.value(forHTTPHeaderField: "x-api-key"), "sk-test")
        XCTAssertEqual(req.value(forHTTPHeaderField: "anthropic-version"), "2026-10-21")
        XCTAssertEqual(req.value(forHTTPHeaderField: "anthropic-beta"), "server-side-fallback-2026-07-01")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(MockProtocol.lastBody)) as? [String: Any])
        XCTAssertEqual(body["model"] as? String, "claude-opus-5-5")
        XCTAssertEqual(body["stream"] as? Bool, true)
        XCTAssertEqual(body["fallbacks"] as? String, "default")
        XCTAssertEqual((body["output_config"] as? [String: String])?["effort"], "low")
        XCTAssertNil(body["thinking"]); XCTAssertNil(body["temperature"])
    }

    func testHaikuOmitsFallbacks() throws {
        let c = try client(model: "claude-haiku-5-5")
        let body = try JSONSerialization.jsonObject(with: c.requestBody(TransformRequest(mode: .fix, text: "x"))) as! [String: Any]
        XCTAssertNil(body["fallbacks"])
        XCTAssertNil(c.urlRequest(TransformRequest(mode: .fix, text: "x")).value(forHTTPHeaderField: "anthropic-beta"))
    }

    func testFallbackResetsPartialText() async throws {
        MockProtocol.chunks = sse(["partial ", "Clean answer."], fallbackAfter: 1)
        let out = try await client().transform(TransformRequest(mode: .fix, text: "x"))
        XCTAssertEqual(out, "Clean answer.")
    }

    func testErrorsMap() async throws {
        let cases: [(Int, AIError)] = [(401, .unauthorized), (429, .rateLimited), (529, .overloaded), (400, .api("bad thing"))]
        for (code, expected) in cases {
            MockProtocol.status = code
            MockProtocol.chunks = ["{\"type\":\"error\",\"error\":{\"type\":\"x\",\"message\":\"bad thing\"}}"]
            do { _ = try await client().transform(TransformRequest(mode: .fix, text: "x")); XCTFail("no error for \(code)") }
            catch { XCTAssertEqual(error as? AIError, expected) }
        }
    }

    func testRefusalAndMissingKey() async throws {
        MockProtocol.chunks = sse(["no"], stop: "refusal")
        do { _ = try await client().transform(TransformRequest(mode: .fix, text: "x")); XCTFail() }
        catch { XCTAssertEqual(error as? AIError, .refused) }
        do { _ = try await client(key: " ").transform(TransformRequest(mode: .fix, text: "x")); XCTFail() }
        catch { XCTAssertEqual(error as? AIError, .missingKey) }
    }

    func testWordDiffToggleAndResolve() {
        var segs = WordDiff.segments("Teh cat sat on teh mat", "The cat sat on the mat")
        XCTAssertEqual(WordDiff.changeCount(segs), 2)
        XCTAssertEqual(WordDiff.resolve(segs), "The cat sat on the mat")
        guard case .change(let id, _, _, _)? = segs.first(where: { if case .change = $0 { return true }; return false }) else { return XCTFail() }
        WordDiff.toggle(&segs, id: id)
        XCTAssertEqual(WordDiff.resolve(segs), "Teh cat sat on the mat")
        XCTAssertEqual(WordDiff.segments("same", "same"), [.same("same")])
    }

    func testWordDiffJoinsAdjacentEditsAndHandlesUnicode() {
        let segs = WordDiff.segments("I has went home", "I have gone home")
        XCTAssertEqual(WordDiff.changeCount(segs), 1)
        XCTAssertEqual(WordDiff.resolve(segs), "I have gone home")
        let pl = WordDiff.segments("Zażółć gęślą jaźn", "Zażółć gęślą jaźń")
        XCTAssertEqual(WordDiff.changeCount(pl), 1)
        XCTAssertEqual(WordDiff.resolve(pl), "Zażółć gęślą jaźń")
    }
}
