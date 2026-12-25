#!/usr/bin/env bash
# Run the agent core on this machine as the phone's brain (voice-io.md
# host-brain loop): speech engines local, chat forwarded upstream.
#   VOICE=fr_FR-siwis-medium ./host-brain.sh
set -euo pipefail

cd "$(dirname "$0")"
root="$(pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

export LETHE_HOST_BRAIN=1
export LETHE_AUDIO_TMP="$tmp/audio"
export LETHE_WHISPER_BIN="$root/dist/host/whisper-cli"
export LETHE_WHISPER_MODEL="$root/models/ggml-tiny.bin"
export LETHE_PIPER_BIN="$root/dist/host/piper"
export LETHE_PIPER_MODEL="$root/models/piper/${VOICE:-en_US-kristin-medium}.onnx"
# OVHcloud refuses prompts over 1000 characters from callers without a key.
if [ -z "${LETHE_LLM_UPSTREAM:-}${LETHE_LLM_KEY:-}" ]; then
    export LETHE_LLM_MAX_CHARS="${LETHE_LLM_MAX_CHARS:-950}"
fi
export LETHE_LLM_UPSTREAM="${LETHE_LLM_UPSTREAM:-https://oai.endpoints.kepler.ai.cloud.ovh.net/v1}"
export LETHE_LLM_MODEL="${LETHE_LLM_MODEL:-Qwen3.8-27B}"

cargo build --quiet --manifest-path ../../agent/Cargo.toml
if [ "$(adb get-state 2>/dev/null || true)" = "device" ]; then
    adb reverse tcp:8080 tcp:8080 >/dev/null
    echo "Phone connected to this brain."
else
    echo "No phone: plug it in, then run: adb reverse tcp:8080 tcp:8080"
fi
../../agent/target/debug/lethe-agent
