import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Claude via the Anthropic Messages API, streamed over HTTPS.
/// Raw HTTP because there is no official Anthropic SDK for Swift.
public final class ClaudeClient: @unchecked Sendable {
    public static let defaultModel = "claude-opus-5-5"
    public static let apiURL = URL(string: "https://api.anthropic.com/v1/messages")!
    static let apiVersion = "2026-10-21"
    static let fallbackBeta = "server-side-fallback-2026-07-01"

    /// Models offered in settings: id and label.
    public static let models: [(id: String, label: String)] = [
        ("claude-opus-5-5", "Claude Opus 5.5 (best quality)"),
        ("claude-sonnet-5-5", "Claude Sonnet 5.5 (balanced)"),
        ("claude-haiku-5-5", "Claude Haiku 5.5 (fastest)"),
    ]

    let apiKey: String
    let model: String
    let prompts: PromptBuilder
    let endpoint: URL
    let configuration: URLSessionConfiguration
    private let lock = NSLock()
    private var current: StreamTask?

    public init(apiKey: String, model: String = ClaudeClient.defaultModel, prompts: PromptBuilder,
                endpoint: URL = ClaudeClient.apiURL, configuration: URLSessionConfiguration = .ephemeral) {
        self.apiKey = apiKey; self.model = model; self.prompts = prompts; self.endpoint = endpoint
        configuration.timeoutIntervalForRequest = 90
        self.configuration = configuration
    }

    /// Server-side refusal fallback exists on these models (not Haiku).
    var supportsFallbacks: Bool {
        ["claude-opus-5-5", "claude-sonnet-5-5", "claude-opus-5", "claude-fable-5"].contains { model.hasPrefix($0) }
    }

    public func requestBody(_ r: TransformRequest) -> Data {
        var body: [String: Any] = [
            "model": model,
            "max_tokens": min(r.text.utf16.count * 2 + 2048, 32_000),
            "stream": true,
            "system": prompts.system(r),
            "messages": [["role": "user", "content": prompts.user(r)]],
            // Rewrites are simple: low effort keeps latency down on a phone.
            "output_config": ["effort": "low"],
        ]
        if supportsFallbacks { body["fallbacks"] = "default" }
        return try! JSONSerialization.data(withJSONObject: body, options: [.sortedKeys])
    }

    func urlRequest(_ r: TransformRequest) -> URLRequest {
        var q = URLRequest(url: endpoint)
        q.httpMethod = "POST"
        q.setValue(apiKey, forHTTPHeaderField: "x-api-key")
        q.setValue(Self.apiVersion, forHTTPHeaderField: "anthropic-version")
        q.setValue("application/json", forHTTPHeaderField: "content-type")
        if supportsFallbacks { q.setValue(Self.fallbackBeta, forHTTPHeaderField: "anthropic-beta") }
        q.httpBody = requestBody(r)
        return q
    }

    /// Streams the rewrite. `onEvent` runs on a background queue. Returns the cleaned final text.
    public func transform(_ r: TransformRequest, onEvent: @escaping @Sendable (SSEParser.Event) -> Void = { _ in }) async throws -> String {
        if apiKey.trimmingCharacters(in: .whitespaces).isEmpty { throw AIError.missingKey }
        let raw: String = try await withCheckedThrowingContinuation { cont in
            let task = StreamTask(request: urlRequest(r), configuration: configuration, onEvent: onEvent) { result in
                cont.resume(with: result)
            }
            lock.lock(); current = task; lock.unlock()
            task.start()
        }
        return OutputCleaner.clean(original: r.text, output: raw)
    }

    public func cancel() {
        lock.lock(); let t = current; lock.unlock()
        t?.cancel()
    }
}

func mapError(status: Int, body: Data) -> AIError {
    let msg = ((try? JSONSerialization.jsonObject(with: body)) as? [String: Any])
        .flatMap { $0["error"] as? [String: Any] }?["message"] as? String ?? "HTTP \(status)"
    switch status {
    case 401, 403: return .unauthorized
    case 429: return .rateLimited
    case 503, 529: return .overloaded
    default: return .api(msg)
    }
}

/// Delegate-based streaming so it works the same on iOS and on Linux (FoundationNetworking has no `bytes(for:)`).
final class StreamTask: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let request: URLRequest
    private let onEvent: @Sendable (SSEParser.Event) -> Void
    private var completion: ((Result<String, Error>) -> Void)?
    private var session: URLSession!
    private let parser = SSEParser()
    private var buffer = Data()
    private var status = 200
    private var errorBody = Data()
    private var cancelled = false
    private let lock = NSLock()

    init(request: URLRequest, configuration: URLSessionConfiguration, onEvent: @escaping @Sendable (SSEParser.Event) -> Void,
         completion: @escaping (Result<String, Error>) -> Void) {
        self.request = request; self.onEvent = onEvent; self.completion = completion
        super.init()
        let q = OperationQueue(); q.maxConcurrentOperationCount = 1
        session = URLSession(configuration: configuration, delegate: self, delegateQueue: q)
    }

    func start() { session.dataTask(with: request).resume() }

    func cancel() {
        lock.lock(); cancelled = true; lock.unlock()
        session.invalidateAndCancel()
        finish(.failure(AIError.cancelled))
    }

    private func finish(_ r: Result<String, Error>) {
        lock.lock(); let c = completion; completion = nil; lock.unlock()
        c?(r)
    }

    func urlSession(_ s: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        status = (response as? HTTPURLResponse)?.statusCode ?? 200
        completionHandler(.allow)
    }

    func urlSession(_ s: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        if !(200..<300).contains(status) { errorBody.append(data); return }
        buffer.append(data)
        while let nl = buffer.firstIndex(of: 0x0A) {
            let lineData = buffer[buffer.startIndex..<nl]
            buffer.removeSubrange(buffer.startIndex...nl)
            parser.line(String(decoding: lineData, as: UTF8.self)).forEach(onEvent)
        }
    }

    func urlSession(_ s: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        defer { s.finishTasksAndInvalidate() }
        lock.lock(); let wasCancelled = cancelled; lock.unlock()
        if wasCancelled { return finish(.failure(AIError.cancelled)) }
        if let error { return finish(.failure(AIError.network(error.localizedDescription))) }
        if !(200..<300).contains(status) { return finish(.failure(mapError(status: status, body: errorBody))) }
        if !buffer.isEmpty { parser.line(String(decoding: buffer, as: UTF8.self)).forEach(onEvent); buffer.removeAll() }
        parser.finish().forEach(onEvent)
        if let e = parser.error { return finish(.failure(e.lowercased().contains("overloaded") ? AIError.overloaded : AIError.api(e))) }
        if parser.stopReason == "refusal" { return finish(.failure(AIError.refused)) }
        finish(.success(parser.text))
    }
}
