"""Check a converted Whisper LiteRT build on a clip (issue #184).

  python verify.py MODEL_DIR CLIP.wav [--expect "text"]

Runs encoder.tflite and decoder.tflite on the CPU interpreter, decodes
greedily as the app does (greedy.py mirrors WhisperGreedyDecoder.kt)
and prints the text; with --expect, exits non-zero when it differs.
The mel features come from transformers' extractor, which the app's
WhisperFeatures.kt follows.
"""

import argparse
import os
import sys
import time

import numpy as np
import soundfile as sf
from ai_edge_litert.interpreter import Interpreter
from transformers import WhisperProcessor

import greedy
import whisper_static as ws
from convert import MODEL_ID


def load_clip(path):
    audio, sr = sf.read(path, dtype="float32")
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != 16000:
        audio = np.interp(np.arange(0, len(audio), sr / 16000), np.arange(len(audio)), audio).astype(np.float32)
    return audio


def main():
    p = argparse.ArgumentParser()
    p.add_argument("model_dir")
    p.add_argument("clip")
    p.add_argument("--expect")
    a = p.parse_args()

    proc = WhisperProcessor.from_pretrained(MODEL_ID)
    feats = proc(load_clip(a.clip), sampling_rate=16000, return_tensors="np").input_features.astype(np.float32)

    encoder = Interpreter(model_path=os.path.join(a.model_dir, "encoder.tflite"), num_threads=os.cpu_count())
    decoder = Interpreter(model_path=os.path.join(a.model_dir, "decoder.tflite"), num_threads=os.cpu_count())
    enc, dec = encoder.get_signature_runner(), decoder.get_signature_runner()
    layers = sum(1 for n in dec.get_input_details() if n.startswith("k_cache_self_"))

    start = time.time()
    cross = enc(input_features=feats)
    enc_s = time.time() - start
    caches = {k: v for k, v in ws.decoder_sample(layers).items() if "self" in k}
    caches = {k: v.numpy() for k, v in caches.items()}

    def step(token, position, mask):
        nonlocal caches
        out = dec(
            input_ids=np.array([[token]], dtype=np.int32),
            position_ids=np.array([position], dtype=np.int32),
            attention_mask=mask,
            **caches,
            **cross,
        )
        caches = {k.replace("_out", "_in"): v for k, v in out.items() if "self" in k}
        return out["logits"]

    start = time.time()
    ids = greedy.decode(greedy.prompt(), step)
    dec_s = time.time() - start
    text = proc.tokenizer.decode(ids, skip_special_tokens=True).strip()
    print(f"text: {text}")
    print(f"cpu interpreter: encoder {enc_s:.1f} s, decoder {dec_s:.1f} s for {len(ids)} tokens")
    if a.expect is not None and text != a.expect.strip():
        print(f"expected: {a.expect.strip()}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
