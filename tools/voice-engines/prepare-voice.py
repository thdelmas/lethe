#!/usr/bin/env python3
"""Turn a piper voice into what lethe-tts reads.

Writes model.onnx and tokens.txt to OUT. The metadata is what sherpa-onnx
expects of a piper voice; piper itself keeps it in the .json next to the
model. The weights stay as they are: 8-bit ones are a third of the size but
took more than twice as long to speak on a Pixel 4a 5G.
"""

import json
import sys
from pathlib import Path

import onnx


def main():
    source, out = Path(sys.argv[1]), Path(sys.argv[2])
    config = json.loads(Path(f"{source}.json").read_text(encoding="utf-8"))
    out.mkdir(parents=True, exist_ok=True)

    with open(out / "tokens.txt", "w", encoding="utf-8") as tokens:
        for symbol, ids in config["phoneme_id_map"].items():
            # Two-letter sounds are listed but never looked up: the text
            # is matched one character at a time, and the reader refuses them.
            if len(symbol) == 1 and symbol != "\n":
                tokens.write(f"{symbol} {ids[0]}\n")

    model = onnx.load(source)
    del model.metadata_props[:]
    for key, value in {
        "model_type": "vits",
        "comment": "piper",
        "language": config["language"]["name_english"],
        "voice": config["espeak"]["voice"],
        "version": 1,
        "has_espeak": 1,
        "n_speakers": config["num_speakers"],
        "sample_rate": config["audio"]["sample_rate"],
    }.items():
        entry = model.metadata_props.add()
        entry.key, entry.value = key, str(value)

    onnx.save(model, out / "model.onnx")


if __name__ == "__main__":
    main()
