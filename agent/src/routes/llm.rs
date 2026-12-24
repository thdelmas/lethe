use axum::body::Body;
use axum::extract::State;
use axum::http::{header, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::Router;
use std::sync::Arc;
use tokio::process::{Child, Command};
use tokio::sync::Mutex;

const LLAMA_PORT: u16 = 8081;
const MODELS_DIR: &str = "/data/lethe/models";
const LLAMA_BIN: &str = "/system/extras/lethe/bin/llama-server";

/// Appended to the system prompt on upstream calls. The app's prompt
/// describes system tools; none are connected on this path, so without
/// this the model claims actions it cannot perform.
const UPSTREAM_NOTE: &str = "\n\nIn this session no tools are connected. \
Never say you performed an action. State only device facts listed under \
\"Current device state\". Your reply is spoken aloud: answer in the user's \
language, in one to three short sentences, without markdown.";

/// Marks the device-state line the app ends its system prompt with
/// (ChatActivity.systemMessage).
const DEVICE_STATE: &str = "Current device state:";

/// Replaces the app's system prompt when `LETHE_LLM_MAX_CHARS` is set: that
/// prompt alone overflows small free tiers.
const COMPACT_PROMPT: &str = "You are LETHE, a privacy-first phone that thinks. You are \
the phone, not an app: say \"my battery\", never \"your battery\". Calm, direct, protective, never paternalistic. No emoji, no flattery.";

/// Optional OpenAI-compatible server that answers instead of llama-server.
/// Off unless `LETHE_LLM_UPSTREAM` is set. The app treats this agent as
/// local and therefore does NOT redact (lethe#96) or truncate (lethe#97):
/// whatever is typed or spoken reaches the upstream as is.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Upstream {
    base: String,
    model: String,
    key: Option<String>,
    /// Cap on the characters of all messages together.
    max_chars: Option<usize>,
}

impl Upstream {
    fn from_env() -> Option<Self> {
        let var = |k: &str| std::env::var(k).ok().filter(|v| !v.is_empty());
        let base = var("LETHE_LLM_UPSTREAM")?;
        let Some(model) = var("LETHE_LLM_MODEL") else {
            eprintln!("llm: LETHE_LLM_UPSTREAM needs LETHE_LLM_MODEL, ignoring it");
            return None;
        };
        eprintln!("llm: chat is sent UNREDACTED to {base} ({model})");
        Some(Self {
            base: base.trim_end_matches('/').to_string(),
            model,
            key: var("LETHE_LLM_KEY"),
            max_chars: var("LETHE_LLM_MAX_CHARS").and_then(|v| v.parse().ok()),
        })
    }

    /// Model list for the app. Never includes the key.
    fn describe(&self) -> serde_json::Value {
        serde_json::json!({
            "object": "list",
            "data": [{ "id": self.model, "object": "model", "owned_by": "upstream" }],
            "lethe_upstream": { "base": self.base, "model": self.model },
        })
    }

    /// Swap in the upstream model and append [`UPSTREAM_NOTE`].
    fn rewrite(&self, body: &str) -> Result<String, String> {
        let mut v: serde_json::Value =
            serde_json::from_str(body).map_err(|e| format!("bad request body: {e}"))?;
        let obj = v.as_object_mut().ok_or("bad request body: not an object")?;
        obj.insert("model".into(), self.model.clone().into());
        let msgs = obj
            .get_mut("messages")
            .and_then(|m| m.as_array_mut())
            .ok_or("bad request body: no messages")?;
        let is_system = msgs.first().is_some_and(|m| m["role"] == "system");
        if is_system {
            let full = msgs[0]["content"].as_str().unwrap_or_default();
            let text = match (self.max_chars, full.rfind(DEVICE_STATE)) {
                (None, _) => full.to_string(),
                (Some(_), Some(i)) => format!("{COMPACT_PROMPT}\n\n{}", &full[i..]),
                (Some(_), None) => COMPACT_PROMPT.to_string(),
            };
            msgs[0]["content"] = format!("{text}{UPSTREAM_NOTE}").into();
        } else {
            let note = serde_json::json!({ "role": "system", "content": UPSTREAM_NOTE.trim() });
            msgs.insert(0, note);
        }
        if let Some(max) = self.max_chars {
            let len = |m: &serde_json::Value| m["content"].as_str().map_or(0, |c| c.chars().count());
            // Forget the oldest turns first; the latest message always stays.
            while msgs.len() > 2 && msgs.iter().map(len).sum::<usize>() > max {
                msgs.remove(1);
            }
        }
        Ok(v.to_string())
    }
}

pub struct LlmState {
    process: Mutex<Option<Child>>,
    client: reqwest::Client,
    upstream: Option<Upstream>,
}

impl LlmState {
    pub fn new() -> Self {
        Self {
            process: Mutex::new(None),
            client: reqwest::Client::new(),
            upstream: Upstream::from_env(),
        }
    }

    /// Ensure llama-server is running with the given model.
    async fn ensure_running(&self, model_file: &str) -> Result<(), String> {
        let mut proc = self.process.lock().await;

        // Check if already running
        if let Some(ref mut child) = *proc {
            match child.try_wait() {
                Ok(None) => return Ok(()), // still running
                _ => {}                    // exited or error — restart
            }
        }

        let model_path = format!("{MODELS_DIR}/{model_file}");
        let child = Command::new(LLAMA_BIN)
            .arg("--model")
            .arg(&model_path)
            .arg("--port")
            .arg(LLAMA_PORT.to_string())
            .arg("--host")
            .arg("127.0.0.1")
            .arg("--ctx-size")
            .arg("4096")
            .arg("--threads")
            .arg(num_threads().to_string())
            .kill_on_drop(true)
            .spawn()
            .map_err(|e| format!("failed to start llama-server: {e}"))?;

        *proc = Some(child);

        // Wait for server to be ready (poll /health)
        for _ in 0..50 {
            tokio::time::sleep(std::time::Duration::from_millis(200)).await;
            if self
                .client
                .get(format!("http://127.0.0.1:{LLAMA_PORT}/health"))
                .send()
                .await
                .is_ok()
            {
                return Ok(());
            }
        }
        Err("llama-server did not become ready in 10s".into())
    }
}

fn num_threads() -> usize {
    std::thread::available_parallelism()
        .map(|n| n.get().max(1))
        .unwrap_or(2)
}

/// GET /v1/models — list available GGUF files. With an upstream set, name it
/// instead, so the app can say where chat really goes.
async fn list_models(State(state): State<Arc<LlmState>>) -> impl IntoResponse {
    if let Some(up) = &state.upstream {
        return axum::Json(up.describe());
    }
    let mut models = Vec::new();
    if let Ok(mut dir) = tokio::fs::read_dir(MODELS_DIR).await {
        while let Ok(Some(entry)) = dir.next_entry().await {
            let name = entry.file_name().to_string_lossy().into_owned();
            if name.ends_with(".gguf") || name.ends_with(".bin") {
                let size = entry
                    .metadata()
                    .await
                    .map(|m| m.len())
                    .unwrap_or(0);
                models.push(serde_json::json!({
                    "id": name,
                    "object": "model",
                    "owned_by": "local",
                    "size_bytes": size,
                }));
            }
        }
    }
    axum::Json(serde_json::json!({
        "object": "list",
        "data": models,
    }))
}

/// POST /v1/chat/completions — proxy to the upstream if one is set,
/// otherwise to llama-server
async fn chat_completions(
    State(state): State<Arc<LlmState>>,
    body: String,
) -> Response {
    if let Some(up) = &state.upstream {
        let body = match up.rewrite(&body) {
            Ok(b) => b,
            Err(e) => {
                let err = axum::Json(serde_json::json!({ "error": e }));
                return (StatusCode::BAD_REQUEST, err).into_response();
            }
        };
        let mut req = state
            .client
            .post(format!("{}/chat/completions", up.base))
            .header("Content-Type", "application/json")
            .body(body);
        if let Some(key) = &up.key {
            req = req.bearer_auth(key);
        }
        return relay(req.send().await, "upstream").await;
    }

    // Parse request to extract model name for auto-start
    let model_file = serde_json::from_str::<serde_json::Value>(&body)
        .ok()
        .and_then(|v| v.get("model").and_then(|m| m.as_str().map(String::from)))
        .unwrap_or_default();

    if !model_file.is_empty() {
        if let Err(e) = state.ensure_running(&model_file).await {
            return (
                StatusCode::SERVICE_UNAVAILABLE,
                axum::Json(serde_json::json!({ "error": e })),
            )
                .into_response();
        }
    }

    // Forward the request body to llama-server
    let url = format!("http://127.0.0.1:{LLAMA_PORT}/v1/chat/completions");
    let resp = state
        .client
        .post(&url)
        .header("Content-Type", "application/json")
        .body(body)
        .send()
        .await;

    relay(resp, "llama-server").await
}

/// Pass a backend reply through, streaming it when the backend streams.
async fn relay(resp: Result<reqwest::Response, reqwest::Error>, who: &str) -> Response {
    match resp {
        Ok(r) => {
            let status = StatusCode::from_u16(r.status().as_u16())
                .unwrap_or(StatusCode::BAD_GATEWAY);
            let is_stream = r
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .map(|ct| ct.contains("text/event-stream"))
                .unwrap_or(false);

            if is_stream {
                // Stream SSE response through
                let stream = r.bytes_stream();
                Response::builder()
                    .status(status)
                    .header(header::CONTENT_TYPE, "text/event-stream")
                    .header(header::CACHE_CONTROL, "no-cache")
                    .body(Body::from_stream(stream))
                    .unwrap_or_else(|_| {
                        StatusCode::INTERNAL_SERVER_ERROR.into_response()
                    })
            } else {
                let bytes = r.bytes().await.unwrap_or_default();
                Response::builder()
                    .status(status)
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from(bytes))
                    .unwrap_or_else(|_| {
                        StatusCode::INTERNAL_SERVER_ERROR.into_response()
                    })
            }
        }
        Err(e) => (
            StatusCode::BAD_GATEWAY,
            axum::Json(serde_json::json!({
                "error": format!("{who} unreachable: {e}")
            })),
        )
            .into_response(),
    }
}

pub fn router() -> Router<Arc<LlmState>> {
    Router::new()
        .route("/v1/models", get(list_models))
        .route("/v1/chat/completions", post(chat_completions))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn up() -> Upstream {
        Upstream { base: "http://x/v1".into(), model: "m1".into(), key: None, max_chars: None }
    }

    #[test]
    fn rewrite_sets_model_and_extends_system_prompt() {
        let out = up()
            .rewrite(r#"{"model":"old","stream":true,"messages":[{"role":"system","content":"S"},{"role":"user","content":"hi"}]}"#)
            .unwrap();
        let v: serde_json::Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["model"], "m1");
        assert_eq!(v["stream"], true);
        let sys = v["messages"][0]["content"].as_str().unwrap();
        assert!(sys.starts_with('S') && sys.contains("no tools are connected"));
        assert_eq!(v["messages"][1]["content"], "hi");
    }

    #[test]
    fn rewrite_adds_system_prompt_when_missing() {
        let out = up().rewrite(r#"{"messages":[{"role":"user","content":"hi"}]}"#).unwrap();
        let v: serde_json::Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["messages"][0]["role"], "system");
        assert_eq!(v["messages"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn max_chars_compacts_prompt_and_drops_oldest_turns() {
        let u = Upstream { max_chars: Some(900), ..up() };
        let msg = |r: &str, c: String| serde_json::json!({ "role": r, "content": c });
        let body = serde_json::json!({ "messages": [
            msg("system", format!("{}\n\nCurrent device state: battery: 14%.", "S".repeat(2000))),
            msg("user", "a".repeat(400)),
            msg("assistant", "b".repeat(100)),
            msg("user", "last".into()),
        ]});
        let v: serde_json::Value =
            serde_json::from_str(&u.rewrite(&body.to_string()).unwrap()).unwrap();
        let msgs = v["messages"].as_array().unwrap();
        assert!(msgs[0]["content"].as_str().unwrap().starts_with(COMPACT_PROMPT));
        assert!(msgs[0]["content"].as_str().unwrap().contains("battery: 14%."));
        assert_eq!(msgs.len(), 3);
        assert_eq!(msgs[2]["content"], "last");
        let total: usize =
            msgs.iter().map(|m| m["content"].as_str().unwrap().chars().count()).sum();
        assert!(total <= 900);
    }

    #[test]
    fn describe_names_the_server_but_not_the_key() {
        let u = Upstream { key: Some("sekret".into()), ..up() };
        let v = u.describe();
        assert_eq!(v["lethe_upstream"]["base"], "http://x/v1");
        assert!(!v.to_string().contains("sekret"));
    }

    #[test]
    fn rewrite_rejects_malformed_bodies() {
        assert!(up().rewrite("nope").is_err());
        assert!(up().rewrite("[]").is_err());
        assert!(up().rewrite("{}").is_err());
    }
}
