use axum::extract::Multipart;
use axum::http::{header, StatusCode};
use axum::response::IntoResponse;
use axum::routing::post;
use axum::{Json, Router};
use tokio::process::Command;

const WHISPER_BIN: &str = "/system/bin/lethe-whisper";
/// Same program for processors with 8-bit dot products: about 40% faster.
const WHISPER_BIN_FAST: &str = "/system/bin/lethe-whisper-dotprod";
const WHISPER_MODEL: &str = "/system/extras/lethe/voice/ggml-tiny-q8_0.bin";
const SHERPA_BIN: &str = "/system/extras/lethe/bin/sherpa-onnx-offline";
const SHERPA_MODEL_DIR: &str = "/data/lethe/models/sherpa-onnx";
const PIPER_BIN: &str = "/system/extras/lethe/bin/piper";
const PIPER_MODEL: &str = "/data/lethe/models/piper/voice.onnx";
const SHERPA_TTS_BIN: &str = "/system/bin/lethe-tts";
/// One folder per language (model.onnx, tokens.txt) + espeak-ng-data/.
const SHERPA_TTS_MODEL_DIR: &str = "/system/extras/lethe/voice";
/// Recordings pass through here, so only root may look inside.
const TMP_AUDIO: &str = "/data/lethe/audio/clip";

/// Engine paths are env-overridable (same pattern as LETHE_ORGANS_*)
/// so a sideloaded daemon on a diag build can point at engines in
/// /data/local/tmp without a system image rebuild.
fn env_or(var: &str, default: &str) -> String {
    std::env::var(var).unwrap_or_else(|_| default.to_string())
}

/// Path prefix for temporary audio, in a folder made for this user alone.
fn tmp_audio() -> String {
    use std::os::unix::fs::DirBuilderExt;
    let prefix = env_or("LETHE_AUDIO_TMP", TMP_AUDIO);
    if let Some(dir) = std::path::Path::new(&prefix).parent() {
        let _ = std::fs::DirBuilder::new().recursive(true).mode(0o700).create(dir);
    }
    prefix
}

/// POST /v1/audio/transcriptions — OpenAI-compatible STT endpoint.
/// Accepts multipart form with audio file. Tries sherpa-onnx first,
/// falls back to whisper.cpp.
async fn transcribe(mut multipart: Multipart) -> Json<serde_json::Value> {
    // Extract audio file from multipart
    let mut audio_data: Option<Vec<u8>> = None;
    while let Ok(Some(field)) = multipart.next_field().await {
        if field.name() == Some("file") {
            if let Ok(bytes) = field.bytes().await {
                audio_data = Some(bytes.to_vec());
            }
        }
    }

    let data = match audio_data {
        Some(d) if !d.is_empty() => d,
        _ => {
            return Json(serde_json::json!({
                "error": "No audio file in request"
            }));
        }
    };

    // Write audio to temp file
    let tmp = tmp_audio();
    let input_path = format!("{tmp}.webm");
    let wav_path = format!("{tmp}.wav");

    if data.len() > 12 && &data[..4] == b"RIFF" && &data[8..12] == b"WAVE" {
        // Already WAV (the native surfaces send 16 kHz mono PCM; both
        // engines resample anyway) — skip the converter entirely. The
        // device ships neither ffmpeg nor sox, so this is the ONLY
        // on-device path; the converter below serves host/PoC clients
        // posting webm/opus.
        if let Err(e) = tokio::fs::write(&wav_path, &data).await {
            return Json(serde_json::json!({ "error": format!("write tmp: {e}") }));
        }
    } else {
        if let Err(e) = tokio::fs::write(&input_path, &data).await {
            return Json(serde_json::json!({ "error": format!("write tmp: {e}") }));
        }
        // Convert to WAV (16kHz mono) — required by both engines
        let ffmpeg = Command::new("ffmpeg")
            .args(["-y", "-i", &input_path, "-ar", "16000", "-ac", "1", &wav_path])
            .output()
            .await;

        if ffmpeg.is_err() || !ffmpeg.as_ref().unwrap().status.success() {
            // Try sox as fallback
            let sox = Command::new("sox")
                .args([&input_path, "-r", "16000", "-c", "1", &wav_path])
                .output()
                .await;
            if sox.is_err() || !sox.as_ref().unwrap().status.success() {
                let _ = tokio::fs::remove_file(&input_path).await;
                return Json(serde_json::json!({
                    "error": "Cannot convert audio to WAV (need ffmpeg or sox)"
                }));
            }
        }
        let _ = tokio::fs::remove_file(&input_path).await;
    }

    // Try sherpa-onnx first (faster, lower memory)
    let text = try_sherpa(&wav_path)
        .await
        .or_else(|| try_whisper_blocking(&wav_path));

    let _ = tokio::fs::remove_file(&wav_path).await;

    match text {
        Some(t) => Json(serde_json::json!({ "text": spoken_words(&t) })),
        None => Json(serde_json::json!({
            "error": "No STT engine available (need sherpa-onnx or whisper.cpp)"
        })),
    }
}

/// Drops the engine's notes about sound that is not speech, such as
/// `[BLANK_AUDIO]` or `(wind blowing)`. Silence comes back empty.
fn spoken_words(raw: &str) -> String {
    let mut out = String::new();
    let mut rest = raw;
    while let Some(start) = rest.find(['[', '(']) {
        let close = if rest[start..].starts_with('[') { ']' } else { ')' };
        let Some(len) = rest[start..].find(close) else {
            break;
        };
        out.push_str(&rest[..start]);
        out.push(' ');
        rest = &rest[start + len + 1..];
    }
    out.push_str(rest);
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

async fn try_sherpa(wav_path: &str) -> Option<String> {
    let model_dir = env_or("LETHE_SHERPA_MODEL_DIR", SHERPA_MODEL_DIR);
    let output = Command::new(env_or("LETHE_SHERPA_BIN", SHERPA_BIN))
        .arg(format!("--tokens={model_dir}/tokens.txt"))
        .arg(format!("--encoder={model_dir}/encoder.onnx"))
        .arg(format!("--decoder={model_dir}/decoder.onnx"))
        .arg(format!("--joiner={model_dir}/joiner.onnx"))
        .arg(wav_path)
        .output()
        .await
        .ok()?;

    if !output.status.success() {
        return None;
    }
    let stdout = String::from_utf8_lossy(&output.stdout);
    // sherpa-onnx outputs transcription after the filename line
    stdout
        .lines()
        .find(|l| !l.starts_with('/') && !l.is_empty())
        .map(|l| l.to_string())
}

fn whisper_bin() -> String {
    let cpu = std::fs::read_to_string("/proc/cpuinfo").unwrap_or_default();
    let has = |feature: &str| cpu.split_whitespace().any(|w| w == feature);
    let fast = has("asimddp") && has("asimdhp") && std::path::Path::new(WHISPER_BIN_FAST).exists();
    env_or("LETHE_WHISPER_BIN", if fast { WHISPER_BIN_FAST } else { WHISPER_BIN })
}

fn try_whisper_blocking(wav_path: &str) -> Option<String> {
    let output = std::process::Command::new(whisper_bin())
        .args([
            "-m",
            &env_or("LETHE_WHISPER_MODEL", WHISPER_MODEL),
            "-f",
            wav_path,
            "--no-timestamps",
            // Without this whisper takes everything for English. Do not
            // shorten --audio-ctx to save time: it then hears short
            // questions two or three times over.
            "--language",
            "auto",
        ])
        .output()
        .ok()?;

    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&output.stdout);
    Some(text.trim().to_string())
}

#[derive(serde::Deserialize)]
struct SpeechRequest {
    input: String,
    /// Optional path to a piper voice model — the app's voice picker
    /// passes this; absent means the default voice.
    #[serde(default)]
    voice: Option<String>,
}

/// POST /v1/audio/speech — OpenAI-compatible TTS endpoint. Tries piper,
/// falls back to sherpa-onnx (which also runs piper .onnx voices and is
/// the easier Android cross-compile). Returns audio/wav. The voice
/// model is the avatar's voice (docs/design/voice-io.md — identity,
/// chosen once).
async fn speak(Json(req): Json<SpeechRequest>) -> axum::response::Response {
    let text = speakable(&req.input);
    if text.is_empty() {
        return (StatusCode::BAD_REQUEST, "empty input").into_response();
    }
    let voice = req.voice.filter(|v| !v.is_empty());
    let out_path = format!("{}-tts.wav", tmp_audio());

    let ok = try_piper(&text, voice.as_deref(), &out_path).await
        || try_sherpa_tts(&text, voice.as_deref(), &out_path).await;

    let wav = if ok { tokio::fs::read(&out_path).await.ok() } else { None };
    let _ = tokio::fs::remove_file(&out_path).await;

    match wav {
        Some(bytes) if !bytes.is_empty() => {
            ([(header::CONTENT_TYPE, "audio/wav")], bytes).into_response()
        }
        _ => (
            StatusCode::SERVICE_UNAVAILABLE,
            "No TTS engine available (need piper or sherpa-onnx-offline-tts)",
        )
            .into_response(),
    }
}

/// Drops Markdown marks, which the voice would read out or stumble on.
fn speakable(text: &str) -> String {
    text.replace(['*', '`', '#', '_', '✓', '✗'], " ").split_whitespace().collect::<Vec<_>>().join(" ")
}

/// The language a reply is written in, among those with a voice. Counts
/// common words; English when nothing decides it.
fn language_of(text: &str) -> &'static str {
    const EN: &str = " the is are and to of in it you your for on with not have i can this what was ";
    const ES: &str = " el la los las es está son y de en que un una por para con no tu su se lo del al \
                      ya hay puedo qué he más ";
    const FR: &str = " le la les est sont et de en que un une pour avec ne pas votre vous je il elle \
                      des du au ce c'est j'ai dans sur plus d'un l'heure a ";
    let lower = text.to_lowercase().replace('’', "'");
    let count = |list: &str| {
        lower
            .split(|c: char| !c.is_alphanumeric() && c != '\'')
            .filter(|w| !w.is_empty() && list.contains(&format!(" {w} ")))
            .count()
    };
    let marks = |set: &str| lower.chars().filter(|c| set.contains(*c)).count();
    let (en, es, fr) = (count(EN), count(ES) + marks("ñ¿¡áíóú"), count(FR) + marks("çèêàùûœ"));
    if es > en && es >= fr {
        "es"
    } else if fr > en {
        "fr"
    } else {
        "en"
    }
}

/// Text on stdin, WAV to --output_file.
async fn try_piper(text: &str, voice: Option<&str>, out_path: &str) -> bool {
    let model =
        voice.map(str::to_string).unwrap_or_else(|| env_or("LETHE_PIPER_MODEL", PIPER_MODEL));
    let mut child = match Command::new(env_or("LETHE_PIPER_BIN", PIPER_BIN))
        .args(["--model", &model, "--output_file", out_path])
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .spawn()
    {
        Ok(c) => c,
        Err(_) => return false,
    };
    if let Some(mut stdin) = child.stdin.take() {
        use tokio::io::AsyncWriteExt;
        let _ = stdin.write_all(text.as_bytes()).await;
    }
    matches!(child.wait().await, Ok(s) if s.success())
}

async fn try_sherpa_tts(text: &str, voice: Option<&str>, out_path: &str) -> bool {
    let dir = env_or("LETHE_SHERPA_TTS_MODEL_DIR", SHERPA_TTS_MODEL_DIR);
    let voice =
        voice.map(str::to_string).unwrap_or_else(|| format!("{dir}/{}", language_of(text)));
    let status = Command::new(env_or("LETHE_SHERPA_TTS_BIN", SHERPA_TTS_BIN))
        .arg("--num-threads=4")
        .arg(format!("--vits-model={voice}/model.onnx"))
        .arg(format!("--vits-tokens={voice}/tokens.txt"))
        .arg(format!("--vits-data-dir={dir}/espeak-ng-data"))
        .arg(format!("--output-filename={out_path}"))
        // Whatever follows is text, even if a reply starts like an option.
        .arg("--")
        .arg(text)
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status()
        .await;
    matches!(status, Ok(s) if s.success())
}

pub fn router() -> Router {
    Router::new()
        .route("/v1/audio/transcriptions", post(transcribe))
        .route("/v1/audio/speech", post(speak))
}

#[cfg(test)]
mod tests {
    use super::{language_of, speakable, spoken_words};

    #[test]
    fn voice_follows_the_reply() {
        for (want, text) in [
            ("en", "Your battery is at 84 percent."),
            ("en", "Timer: 5 min"),
            ("es", "El temporizador de cinco minutos ya está en marcha."),
            ("es", "Listo, la linterna está encendida."),
            ("fr", "Le minuteur de dix minutes est lancé."),
            ("fr", "C'est fait, la lampe est allumée."),
            ("fr", "Votre batterie est à 84 %."),
        ] {
            assert_eq!(language_of(text), want, "{text}");
        }
    }

    #[test]
    fn marks_are_not_spoken() {
        assert_eq!(speakable("## Done\n**Bluetooth** is `off`"), "Done Bluetooth is off");
        assert_eq!(speakable(" ** "), "");
    }

    #[test]
    fn silence_is_empty() {
        assert_eq!(spoken_words(" [BLANK_AUDIO]\n"), "");
        assert_eq!(spoken_words("(wind blowing) [ Silence ]"), "");
    }

    #[test]
    fn speech_survives() {
        assert_eq!(spoken_words(" What is\n my battery? "), "What is my battery?");
        assert_eq!(spoken_words("[MUSIC] Hello (coughs) there"), "Hello there");
        assert_eq!(spoken_words("open [bracket"), "open [bracket");
    }
}
