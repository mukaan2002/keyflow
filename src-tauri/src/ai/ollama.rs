//! Local models through an Ollama server (https://ollama.com). Nothing leaves
//! the machine. Proves the provider interface; quality depends on the model.

use super::{prompts, AiError, AiProvider, CancelToken, StreamUpdate, TransformRequest};
use async_trait::async_trait;
use futures_util::StreamExt;
use serde_json::{json, Value};

pub struct Ollama {
    base_url: String,
    model: String,
    client: reqwest::Client,
}

impl Ollama {
    pub fn new(base_url: String, model: String) -> Self {
        Self { base_url: base_url.trim_end_matches('/').to_string(), model, client: reqwest::Client::new() }
    }
}

#[async_trait]
impl AiProvider for Ollama {
    async fn transform(
        &self,
        req: &TransformRequest,
        cancel: &CancelToken,
        on_update: &mut (dyn for<'a> FnMut(StreamUpdate<'a>) + Send),
    ) -> Result<String, AiError> {
        let body = json!({
            "model": self.model,
            "stream": true,
            "messages": [
                { "role": "system", "content": prompts::system_prompt(req) },
                { "role": "user", "content": prompts::user_message(req) },
            ],
        });
        let resp = self
            .client
            .post(format!("{}/api/chat", self.base_url))
            .json(&body)
            .send()
            .await
            .map_err(|e| AiError::Network(format!("Ollama at {}: {e}", self.base_url)))?;
        if !resp.status().is_success() {
            let status = resp.status();
            let t = resp.text().await.unwrap_or_default();
            return Err(AiError::Api(format!("Ollama returned {status}: {t}")));
        }
        let mut out = String::new();
        let mut pending: Vec<u8> = vec![];
        let mut stream = resp.bytes_stream();
        while let Some(chunk) = stream.next().await {
            if cancel.is_cancelled() {
                return Err(AiError::Cancelled);
            }
            pending.extend_from_slice(&chunk.map_err(|e| AiError::Network(e.to_string()))?);
            while let Some(nl) = pending.iter().position(|b| *b == b'\n') {
                let line: Vec<u8> = pending.drain(..=nl).collect();
                let Ok(v) = serde_json::from_slice::<Value>(&line) else { continue };
                if let Some(e) = v["error"].as_str() {
                    return Err(AiError::Api(e.to_string()));
                }
                if let Some(t) = v["message"]["content"].as_str() {
                    out.push_str(t);
                    on_update(StreamUpdate::Delta(t));
                }
            }
        }
        Ok(out)
    }
}
