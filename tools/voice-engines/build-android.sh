#!/usr/bin/env bash
# Build the voice programs and models an arm64 LETHE image ships.
# Output: dist/android/{bin,voice}, picked up by apply-overlays.sh.
# Needs the Android NDK, cmake, python3; run fetch-models.sh first.
set -euo pipefail

cd "$(dirname "$0")"
# shellcheck source=versions.sh
. ./versions.sh
toolchain="$NDK/build/cmake/android.toolchain.cmake"
jobs="${JOBS:-$(($(nproc) / 2 + 1))}"

[[ -f "$toolchain" ]] || { echo "No NDK at $NDK — set ANDROID_NDK_HOME" >&2; exit 1; }
[[ -s models/ggml-tiny.bin ]] || { echo "Run fetch-models.sh first" >&2; exit 1; }
strip="$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip)"

# Args: <url> <revision> <directory>
checkout() {
    [[ -d "$3" ]] || git init -q "$3"
    if [[ "$(git -C "$3" rev-parse HEAD 2>/dev/null)" != "$2" ]]; then
        git -C "$3" fetch -q --depth 1 "$1" "$2"
        git -C "$3" checkout -q FETCH_HEAD
    fi
}

mkdir -p work
rm -rf dist/android
mkdir -p dist/android/bin dist/android/voice

# ── Speech to text: whisper.cpp, for any arm64 and for newer processors ──
checkout https://github.com/ggml-org/whisper.cpp "$WHISPER_CPP_REV" work/whisper.cpp
# Args: <program name> [extra cmake options]
build_whisper() {
    local name="$1"
    shift
    cmake -S work/whisper.cpp -B "work/$name" \
        -DCMAKE_TOOLCHAIN_FILE="$toolchain" \
        -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
        -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_OPENMP=OFF \
        -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_SERVER=OFF "$@" >/dev/null
    cmake --build "work/$name" -j"$jobs" --target whisper-cli
    "$strip" -o "dist/android/bin/$name" "work/$name/bin/whisper-cli"
}
build_whisper lethe-whisper
build_whisper lethe-whisper-dotprod -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16

cmake -S work/whisper.cpp -B work/quantize -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=OFF >/dev/null
cmake --build work/quantize -j"$jobs" --target whisper-quantize
work/quantize/bin/whisper-quantize models/ggml-tiny.bin \
    dist/android/voice/ggml-tiny-q8_0.bin q8_0 >/dev/null

# ── Text to speech: sherpa-onnx, everything linked in ──
checkout https://github.com/k2-fsa/sherpa-onnx "$SHERPA_REV" work/sherpa-onnx
(
    cd work/sherpa-onnx
    export ANDROID_NDK="$NDK" BUILD_SHARED_LIBS=OFF
    export SHERPA_ONNX_ENABLE_BINARY=ON SHERPA_ONNX_ENABLE_JNI=OFF
    export SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF
    # From 23 for onnxruntime; from 27 it would want Google's NNAPI headers.
    export SHERPA_ONNX_ANDROID_PLATFORM=android-26
    # Their script fetches the matching onnxruntime; stop after our program.
    sed "s/^make -j4\$/make -j$jobs sherpa-onnx-offline-tts; exit/" \
        build-android-arm64-v8a.sh | bash
)
tts="work/sherpa-onnx/build-android-arm64-v8a-static"
"$strip" -o dist/android/bin/lethe-tts "$tts/bin/sherpa-onnx-offline-tts"

# ── Voices, and pronunciation data for their languages only ──
[[ -x work/convert-venv/bin/python ]] || python3 -m venv work/convert-venv
work/convert-venv/bin/pip install --quiet onnx==1.19.1
for v in "${VOICES[@]}"; do
    read -r lang path _ <<<"$v"
    work/convert-venv/bin/python prepare-voice.py \
        "models/piper/$(basename "$path").onnx" "dist/android/voice/$lang"
done
tar -xjf models/espeak-ng-data.tar.bz2 -C dist/android/voice --wildcards \
    '*/phontab' '*/phonindex' '*/phondata' '*/intonations' \
    '*/en_dict' '*/es_dict' '*/fr_dict' '*/lang/gmw/en*' '*/lang/roa/es*' '*/lang/roa/fr*'
cp VOICES.md dist/android/voice/

echo
echo "Built:"
du -sh dist/android/bin/* dist/android/voice/*
