# shellcheck shell=bash disable=SC2034  # sourced by the scripts next to it
# Pinned sources for the voice programs and models.
WHISPER_CPP_REV=592feef04a1802b18cbeffd0fd0eb5d02570c2ec
# The last 1.x: 2.0 dropped the built-in pronunciation (espeak-ng) that
# piper voices need.
SHERPA_TAG=v1.13.8
SHERPA_REV=11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf

NDK="${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/27.0.12077973}"

WHISPER_MODEL_URL="https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-tiny.bin"
WHISPER_MODEL_SHA=be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21

ESPEAK_DATA_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/espeak-ng-data.tar.bz2"
ESPEAK_DATA_SHA=4135ccf82e1f40613491c0874d4945ae9e9c7840933d8e25a6f9e003d9ebf533

# Only voices whose recordings, and those of the voice they were tuned from,
# may be reused freely: see VOICES.md. Fields: language, path, sha256.
PIPER_BASE="https://huggingface.co/rhasspy/piper-voices/resolve/6992629d6fdfcf57cbf19cae34e747a532a390f6"
VOICES=(
    "en en/en_US/kristin/medium/en_US-kristin-medium 5849957f929cbf720c258f8458692d6103fff2f0e3d3b19c8259474bb06a18d4"
    "es es/es_ES/davefx/medium/es_ES-davefx-medium d2c9224e122321aac3c33343957fff4d0f465226cb74c66b0f520ca3f8c0dd07"
    "fr fr/fr_FR/siwis/medium/fr_FR-siwis-medium b1d946fd68d0347155fa59bce0a018924abbef3c1561181db45ca463d83963ef"
)
