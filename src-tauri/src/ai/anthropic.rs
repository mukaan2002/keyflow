//! Claude via the Anthropic Messages API (streaming, raw HTTPS; there is no
//! official Rust SDK). TLS is provided by the OS (Secure Transport / SChannel).

use super::{prompts, AiError, AiProvider, CancelToken, StreamUpdate, TransformRequest};
use async_trait::async_trait;
use futures_util::StreamExt;
use serde_json::{json, Value};

pub const DEFAULT_MODEL: &str = "claude-opus-5-5";
pub const API_URL: &str = "https://api.anthropic.com/v1/messages";
const API_VERSION: &str = "2026-10-21";
const FALLBACK_BETA: &str = "server-side-fallback-2026-07-01";

/// Models offered in Settings (id, label).
pub const MODELS: &[(&str, &str)] = &[
    ("claude-opus-5-5", "Claude Opus 5.5 (best quality)"),
    ("claude-sonnet-5-5", "Claude Sonnet 5.5 (balanced)"),
    ("claude-haiku-5-5", "Claude Haiku 5.5 (fastest)"),
];

pub struct Anthropic {
    endpoint: String,
    api_key: String,
    model: String,
    client: reqwest::Client,
}

impl Anthropic {
    pub fn new(api_key: String, model: String) -> Self {
        let client = reqwest::Client::builder()
            .connect_timeout(std::time::Duration::from_secs(10))
            .timeout(std::time::Duration::from_secs(120))
            .build()
            .expect("http client");
        // KEYFLOW_ANTHROPIC_URL lets tests point at a mock server or a proxy.
        let endpoint = std::env::var("KEYFLOW_ANTHROPIC_URL").unwrap_or_else(|_| API_URL.to_string());
        Self { endpoint, api_key, model, client }
    }

    /// Server-side refusal fallback is available on these models (not on Haiku).
    fn supports_fallbacks(&self) -> bool {
        ["claude-opus-5-5", "claude-sonnet-5-5", "claude-opus-5", "claude-fable-5"]
            .iter()
            .any(|m| self.model.starts_with(m))
    }

    pub fn request_body(&self, req: &TransformRequest) -> Value {
        // Output is a rewrite of the input: budget generously relative to its size.
        let max_tokens = (req.text.chars().count() as u32 * 2 + 2048).min(32_000);
        let mut body = json!({
            "model": self.model,
            "max_tokens": max_tokens,
            "stream": true,
            "system": prompts::system_prompt(req),
            "messages": [{ "role": "user", "content": prompts::user_message(req) }],
            // Rewrites are simple: low effort keeps latency down.
            "output_config": { "effort": "low" },
        });
        if self.supports_fallbacks() {
            body["fallbacks"] = json!("default");
        }
        body
    }
}

/// Incremental parser for the Messages API's server-sent events.
#[derive(Default)]
pub struct SseParser {
    /// Bytes of an incomplete UTF-8 character split across network chunks.
    pending: Vec<u8>,
    buf: String,
    pub text: String,
    pub stop_reason: Option<String>,
    pub error: Option<String>,
}

pub enum SseEvent {
    Delta(String),
    Reset,
}

impl SseParser {
    /// Feed raw network bytes; returns the text-level events they produced.
    pub fn feed_bytes(&mut self, chunk: &[u8]) -> Vec<SseEvent> {
        self.pending.extend_from_slice(chunk);
        let valid = match std::str::from_utf8(&self.pending) {
            Ok(s) => s.len(),
            Err(e) if e.error_len().is_none() => e.valid_up_to(), // incomplete tail: wait
            Err(_) => self.pending.len(),                          // invalid: decode lossily
        };
        let text = String::from_utf8_lossy(&self.pending[..valid]).into_owned();
        self.pending.drain(..valid);
        self.feed(&text)
    }

    /// Feed decoded text; returns the text-level events it produced.
    pub fn feed(&mut self, chunk: &str) -> Vec<SseEvent> {
        self.buf.push_str(&chunk.replace("\r\n", "\n"));
        let mut out = vec![];
        while let Some(idx) = self.buf.find("\n\n") {
            let frame: String = self.buf[..idx].to_string();
            self.buf.drain(..idx + 2);
            let data: String = frame
                .lines()
                .filter_map(|l| l.strip_prefix("data:"))
                .map(|d| d.trim_start())
                .collect::<Vec<_>>()
                .join("\n");
            if data.is_empty() {
                continue;
            }
            let Ok(v) = serde_json::from_str::<Value>(&data) else { continue };
            match v["type"].as_str().unwrap_or("") {
                "content_block_start" => {
                    // A fallback block means another model takes over; drop partial text.
                    if v["content_block"]["type"] == "fallback" && !self.text.is_empty() {
                        self.text.clear();
                        out.push(SseEvent::Reset);
                    }
                }
                "content_block_delta" => {
                    if v["delta"]["type"] == "text_delta" {
                        if let Some(t) = v["delta"]["text"].as_str() {
                            self.text.push_str(t);
                            out.push(SseEvent::Delta(t.to_string()));
                        }
                    }
                }
                "message_delta" => {
                    if let Some(r) = v["delta"]["stop_reason"].as_str() {
                        self.stop_reason = Some(r.to_string());
                    }
                }
                "error" => {
                    self.error = Some(v["error"]["message"].as_str().unwrap_or("API error").to_string());
                }
                _ => {}
            }
        }
        out
    }
}

pub fn map_http_error(status: u16, body: &str) -> AiError {
    let msg = serde_json::from_str::<Value>(body)
        .ok()
        .and_then(|v| v["error"]["message"].as_str().map(str::to_string))
        .unwrap_or_else(|| format!("HTTP {status}"));
    match status {
        401 | 403 => AiError::Unauthorized,
        429 => AiError::RateLimited,
        529 | 503 => AiError::Overloaded,
        _ => AiError::Api(msg),
    }
}

#[async_trait]
impl AiProvider for Anthropic {
    async fn transform(
        &self,
        req: &TransformRequest,
        cancel: &CancelToken,
        on_update: &mut (dyn for<'a> FnMut(StreamUpdate<'a>) + Send),
    ) -> Result<String, AiError> {
        let mut builder = self
            .client
            .post(&self.endpoint)
            .header("x-api-key", &self.api_key)
            .header("anthropic-version", API_VERSION)
            .header("content-type", "application/json");
        if self.supports_fallbacks() {
            builder = builder.header("anthropic-beta", FALLBACK_BETA);
        }
        let resp = builder
            .json(&self.request_body(req))
            .send()
            .await
            .map_err(|e| AiError::Network(e.to_string()))?;

        let status = resp.status().as_u16();
        if status != 200 {
            let body = resp.text().await.unwrap_or_default();
            return Err(map_http_error(status, &body));
        }

        let mut parser = SseParser::default();
        let mut stream = resp.bytes_stream();
        while let Some(chunk) = stream.next().await {
            if cancel.is_cancelled() {
                return Err(AiError::Cancelled);
            }
            let chunk = chunk.map_err(|e| AiError::Network(e.to_string()))?;
            for ev in parser.feed_bytes(&chunk) {
                match ev {
                    SseEvent::Delta(t) => on_update(StreamUpdate::Delta(&t)),
                    SseEvent::Reset => on_update(StreamUpdate::Reset),
                }
            }
        }
        if let Some(e) = parser.error {
            return Err(if e.to_lowercase().contains("overloaded") { AiError::Overloaded } else { AiError::Api(e) });
        }
        match parser.stop_reason.as_deref() {
            Some("refusal") => Err(AiError::Refused),
            _ => Ok(parser.text),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_split_sse_frames() {
        let mut p = SseParser::default();
        let mut got = String::new();
        let stream = "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{}}\n\n\
event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"\"}}\n\n\
event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello\"}}\n\n\
event: content_block_delta\r\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\" world.\"}}\r\n\r\n\
event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n";
        // Feed in awkward 7-byte pieces to exercise buffering.
        let bytes = stream.as_bytes();
        for c in bytes.chunks(7) {
            for ev in p.feed(std::str::from_utf8(c).unwrap()) {
                if let SseEvent::Delta(t) = ev {
                    got.push_str(&t)
                }
            }
        }
        assert_eq!(got, "Hello world.");
        assert_eq!(p.text, "Hello world.");
        assert_eq!(p.stop_reason.as_deref(), Some("end_turn"));
    }

    #[test]
    fn multibyte_characters_split_across_chunks() {
        let mut p = SseParser::default();
        let frame = "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Zażółć gęślą jaźń ✦\"}}\n\n";
        for c in frame.as_bytes().chunks(3) {
            p.feed_bytes(c);
        }
        assert_eq!(p.text, "Zażółć gęślą jaźń ✦");
    }

    #[test]
    fn fallback_block_resets_partial_text() {
        let mut p = SseParser::default();
        p.feed("data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"partial\"}}\n\n");
        let ev = p.feed("data: {\"type\":\"content_block_start\",\"content_block\":{\"type\":\"fallback\"}}\n\n");
        assert!(matches!(ev.as_slice(), [SseEvent::Reset]));
        p.feed("data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Final\"}}\n\n");
        assert_eq!(p.text, "Final");
    }

    #[test]
    fn request_body_shape() {
        let a = Anthropic::new("k".into(), DEFAULT_MODEL.into());
        let req = TransformRequest { text: "hello".into(), translate_target: "English".into(), ..Default::default() };
        let b = a.request_body(&req);
        assert_eq!(b["model"], "claude-opus-5-5");
        assert_eq!(b["stream"], true);
        assert_eq!(b["output_config"]["effort"], "low");
        assert_eq!(b["fallbacks"], "default");
        assert!(b.get("thinking").is_none());
        assert!(b.get("temperature").is_none());
        let h = Anthropic::new("k".into(), "claude-haiku-5-5".into());
        assert!(h.request_body(&req).get("fallbacks").is_none());
    }

    #[test]
    fn http_errors_map_to_friendly_messages() {
        assert!(matches!(map_http_error(401, ""), AiError::Unauthorized));
        assert!(matches!(map_http_error(529, ""), AiError::Overloaded));
        match map_http_error(400, r#"{"type":"error","error":{"type":"invalid_request_error","message":"bad"}}"#) {
            AiError::Api(m) => assert_eq!(m, "bad"),
            e => panic!("{e:?}"),
        }
    }
}
