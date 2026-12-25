# voice-engines — STT/TTS engine kit for the agent core

The core's audio routes (`agent/src/routes/audio.rs`) run separate programs
for speech. This kit builds them and fetches the models. All of it runs on
the phone, with no network.

| Program | Does | Built from |
|---|---|---|
| `lethe-whisper`, `lethe-whisper-dotprod` | speech to text; the second needs a newer processor and is about 40% faster | whisper.cpp |
| `lethe-tts` | text to speech in English, Spanish and French | sherpa-onnx |

## Scripts

| Script | What |
|---|---|
| `versions.sh` | pinned sources, models and checksums |
| `fetch-models.sh` | whisper tiny, the piper voices, pronunciation data → `models/` |
| `build-android.sh` | programs and models for the image → `dist/android/` |
| `push-device.sh` | install `dist/android/` on a connected userdebug phone |
| `build-host.sh` | the same engines for this machine → `dist/host/` |
| `host-brain.sh` | run the agent core here (chat, speech, device state) and `adb reverse` the phone onto it |

`work/`, `models/` and `dist/` are gitignored. Where the voices come from
and what their licences ask is in [VOICES.md](VOICES.md).

## In the image

Run `fetch-models.sh`, then `build-android.sh`, before `apply-overlays.sh`.
The overlay step puts the programs in `/system/bin` and the models in
`/system/extras/lethe/voice` (about 230 MB) on arm64 devices. Without a
build it says so and the image has no speech.

## Two test loops

**On the phone:** `push-device.sh`, then restart the agent.

**Host brain (no working daemon on device):** `fetch-models.sh` →
`build-host.sh` → `host-brain.sh`. It starts the agent core on this machine
with `LETHE_HOST_BRAIN=1` (chat, speech and device state only: the full route set
would expose shell and files on the host) and runs
`adb reverse tcp:8080 tcp:8080` so the app's localhost reaches it.
PoC-only posture — see voice-io.md decision 2.

Speech stays on this machine. Chat goes to the OpenAI-compatible server in
`LETHE_LLM_UPSTREAM` / `LETHE_LLM_MODEL` (optional `LETHE_LLM_KEY`). The
default is OVHcloud AI Endpoints without an account: 2 requests per minute
and 1000 characters per prompt, hosted in the EU. `LETHE_LLM_MAX_CHARS`
keeps calls under that cap with a short system prompt and by dropping the
oldest turns. The app considers this brain local, so messages are sent
**without** redaction or truncation.

## Notes

- The agent picks the voice by the language of the reply. The host-brain loop
  uses one voice for everything: `VOICE=fr_FR-siwis-medium ./host-brain.sh`.
- Engine paths can be changed with `LETHE_WHISPER_BIN`,
  `LETHE_WHISPER_MODEL`, `LETHE_PIPER_BIN`, `LETHE_PIPER_MODEL` and
  `LETHE_SHERPA_*`.
