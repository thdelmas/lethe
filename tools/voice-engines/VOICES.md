# Voices and speech programs in LETHE

The voices are piper voices, repackaged by `prepare-voice.py`. Each one was picked because both its own recordings and
those of the voice it was tuned from may be reused and passed on.

| Language | Voice | Recordings | Tuned from |
|---|---|---|---|
| English | kristin | LibriVox, public domain | nothing, trained from scratch |
| Spanish | davefx | OHF-Voice voice-datasets, CC0 | rdh, CC0 |
| French | siwis | SIWIS French Speech Synthesis Database, by P.-E. Honnet, A. Lazaridis, P. N. Garner and J. Yamagishi, [CC BY 4.0](https://datashare.ed.ac.uk/handle/10283/2353) | Hi-Fi TTS reader 92, CC BY 4.0 |

Older copies of the Spanish and French voices, including the ready-made
sherpa-onnx packages, were tuned from the "lessac" voice, whose recordings
are licensed for research only. `versions.sh` pins the newer ones.

| Program | From | Licence |
|---|---|---|
| lethe-whisper, lethe-whisper-dotprod | whisper.cpp | MIT |
| lethe-tts | sherpa-onnx, with onnxruntime and espeak-ng | Apache-2.0, MIT, GPL-3.0 |
| ggml-tiny-q8_0.bin | OpenAI Whisper tiny | MIT |
