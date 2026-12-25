#!/usr/bin/env python3
"""Generate paired streaming inputs with GPT Mobile AI's multilingual Pocket pack.

Use CPython 3.12 on x86_64 Linux with readable CPU topology under /sys.
Install scripts/requirements-voice-mediapipe-smoke.txt in a dedicated venv
with pip --require-hashes --only-binary=:all:. Download the CC-BY-4.0
LiteRT Community Pocket TTS bundle (Kyutai) from SOURCE explicitly.

    python generate_pocket_samples.py pocket_tts_int8.litertlm ./samples

The output directory must be new. Pocket may sample
differently across runs. Reuse a single manifest and its exact WAVs for both
aligners. SDK timing hints are estimates and are never reference annotations.
"""
import argparse
import hashlib
import json
from pathlib import Path
import wave


SOURCE = (
    "https://huggingface.co/litert-community/pocket-tts/resolve/"
    "00c866f2397788f514ab6bbcb931be22afc3b58f/pocket_tts_int8.litertlm"
)
SHA256 = "9c5427cf3fe2d6680f8268e1c06537496be52d818ef12233a461bf193f314b3c"
CASES = (
    ("en", "alba", "en-US", (
        "The blue train stops here.",
        "Wait, wait for the next green light.",
        "Clear water flows slowly through the valley.",
    )),
    ("fr", "estelle", "fr-FR", (
        "Le train arrive en gare.",
        "Bonjour, le soleil brille déjà ce matin.",
        "Écoute la pluie tomber sur les feuilles.",
    )),
    ("pt", "rafael", "pt-BR", (
        "O barco chegou cedo.",
        "São Miguel fica nos Açores.",
        "A música começa depois da ação.",
    )),
)


def digest(path):
    with path.open("rb") as fp:
        return hashlib.file_digest(fp, "sha256").hexdigest()


def synthesize(engine, output, language, voice, locale, index, text):
    import mediapipe as mp
    import numpy as np

    key = f"{language}{index}"
    chunks, packets = [], []
    # Feed separate deltas through the incremental API. The native stream owns
    # packet boundaries. Concatenate each packet once, including the final tail.
    with engine.open_stream(voice_id=voice, locale=locale) as stream:
        pieces = text.split(" ")
        for i, word in enumerate(pieces):
            stream.push_text(word if i + 1 == len(pieces) else word + " ")
        stream.finish_input()
        for chunk in stream:
            if chunk.sample_rate_hz != 24000 or not np.isfinite(chunk.samples).all():
                raise ValueError(f"{key}: invalid Pocket output format")
            chunks.append(chunk.samples.copy())
            packets.append((len(chunk.samples), len(chunk.word_timestamps)))
    if not packets or not chunk.is_final:
        raise ValueError(f"{key}: no final Pocket packet")
    pcm = np.concatenate(chunks)
    if not pcm.size or np.max(np.abs(pcm)) < 1e-4:
        raise ValueError(f"{key}: silent waveform")
    path = output / f"{key}.wav"
    with wave.open(str(path), "wb") as wav:
        wav.setparams((1, 2, 24000, 0, "NONE", "not compressed"))
        wav.writeframes(np.clip(np.rint(pcm * 32768), -32768, 32767).astype("<i2").tobytes())
    print(key, len(pcm), "frames", len(packets), "packets", flush=True)
    return {
        "id": key, "language": language, "path": path.name, "text": text,
        "voice": voice, "locale": locale, "sha256": digest(path),
        "source": SOURCE, "model_sha256": SHA256, "mediapipe": mp.__version__,
        "packet_frames": [p[0] for p in packets], "packet_hints": [p[1] for p in packets],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    for key in ("possible", "present", "online"):
        topology = Path("/sys/devices/system/cpu") / key
        if not topology.is_file() or not topology.read_text(encoding="ascii").strip():
            parser.error(f"MediaPipe requires CPU topology at {topology} on Linux")
    import mediapipe as mp

    if mp.__version__ != "1.2.3" or digest(args.model) != SHA256:
        parser.error("Expected MediaPipe 1.2.3 and pinned seven-language Pocket pack.")
    args.output.mkdir(parents=True, exist_ok=False)
    with mp.tasks.audio.TextToSpeech.create_from_model_path(str(args.model.resolve())) as engine:
        entries = [
            synthesize(engine, args.output, language, voice, locale, index, text)
            for language, voice, locale, texts in CASES
            for index, text in enumerate(texts, start=1)
        ]
    (args.output / "manifest.json").write_text(
        json.dumps(entries, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


if __name__ == "__main__":
    main()
