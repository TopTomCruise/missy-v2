#!/usr/bin/env python3
"""票 #495：把 fixtures/profile-audio-eval.json 的虛構稿合成 16 kHz 單聲道 WAV（停頓、雜訊、音量照題目）。

全程離線，用本機的 Piper 中文聲音：
  <有 piper 的 python> profileAudioClips.py --voice <zh_CN-*.onnx> --out <空資料夾>
"""
import argparse
import json
import os
import wave
from pathlib import Path

os.environ.setdefault("HF_HUB_OFFLINE", "1")
os.environ.setdefault("TRANSFORMERS_OFFLINE", "1")

import numpy as np
from piper_tts import PiperVoice, SynthesisConfig

RATE = 16000
# 只有雜訊那一題：沒有人聲可以算訊噪比，直接用這個音量。
NOISE_ONLY_RMS = 1200.0


def speak(voice: PiperVoice, text: str) -> np.ndarray:
    pcm = b"".join(chunk.audio_int16_bytes for chunk in voice.synthesize(text, SynthesisConfig(length_scale=0.95)))
    samples = np.frombuffer(pcm, dtype="<i2").astype(np.float64)
    target = max(1, round(samples.size * RATE / voice.config.sample_rate))
    return np.interp(np.linspace(0, samples.size - 1, target), np.arange(samples.size), samples)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--voice", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    voice = PiperVoice.load(args.voice, download_dir=args.voice.parent)
    fixture = json.loads((Path(__file__).parent / "fixtures" / "profile-audio-eval.json").read_text(encoding="utf-8"))
    args.out.mkdir(parents=True, exist_ok=True)
    random = np.random.default_rng(495)
    for case in fixture["cases"]:
        parts = [np.zeros(RATE * part // 1000) if isinstance(part, int) else speak(voice, part) for part in case["parts"]]
        audio = np.concatenate(parts) * case.get("gain", 1.0)
        snr = case.get("snrDb")
        if snr is not None:
            spoken = [part for part, source in zip(parts, case["parts"]) if not isinstance(source, int)]
            if spoken:
                level = np.sqrt(np.mean(np.concatenate(spoken) ** 2)) / (10 ** (snr / 20))
            else:
                level = NOISE_ONLY_RMS
            audio = audio + random.normal(0, level, audio.size)
        with wave.open(str(args.out / f"{case['id']}.wav"), "wb") as out:
            out.setnchannels(1)
            out.setsampwidth(2)
            out.setframerate(RATE)
            out.writeframes(np.clip(np.rint(audio), -32768, 32767).astype("<i2").tobytes())
        print(f"{case['id']} {audio.size / RATE:.1f}s")


if __name__ == "__main__":
    main()
