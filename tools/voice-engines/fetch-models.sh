#!/usr/bin/env bash
# Fetch the speech models named in versions.sh into models/.
# Skips files that are already there with the right contents.
set -euo pipefail

cd "$(dirname "$0")"
# shellcheck source=versions.sh
. ./versions.sh
mkdir -p models/piper

has_sum() { [[ -s "$1" ]] && echo "$2  $1" | sha256sum --check --status; }

# Args: <url> <file> <sha256>
fetch() {
    if has_sum "$2" "$3"; then
        echo "have    $2"
        return
    fi
    echo "fetch   $2"
    curl -fSL --retry 3 -o "$2.part" "$1"
    has_sum "$2.part" "$3" || { echo "wrong contents: $1" >&2; exit 1; }
    mv "$2.part" "$2"
}

fetch "$WHISPER_MODEL_URL" models/ggml-tiny.bin "$WHISPER_MODEL_SHA"
fetch "$ESPEAK_DATA_URL" models/espeak-ng-data.tar.bz2 "$ESPEAK_DATA_SHA"
for v in "${VOICES[@]}"; do
    read -r _ path sum <<<"$v"
    name="models/piper/$(basename "$path").onnx"
    fetch "$PIPER_BASE/$path.onnx" "$name" "$sum"
    curl -fsSL --retry 3 -o "$name.json" "$PIPER_BASE/$path.onnx.json"
done
