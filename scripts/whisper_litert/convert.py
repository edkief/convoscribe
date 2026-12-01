"""Convert Whisper Large-v3-Turbo to LiteRT for the GPU (issue #184).

  python convert.py OUT_DIR [--part encoder|decoder|all] [--fp32]

Writes OUT_DIR/encoder.tflite, OUT_DIR/decoder.tflite and
OUT_DIR/metadata.json. Weights are stored as fp16 (activations stay
float32) unless --fp32. Each part is converted on its own; run them in
separate processes when memory is short (the wrapper script does).
"""

import argparse
import json
import os

import litert_torch
import torch
from litert_torch.generative.quantize import quant_recipes
from transformers import WhisperForConditionalGeneration

import whisper_static as ws

MODEL_ID = "openai/whisper-large-v3-turbo"


def convert(part, out_dir, fp16):
    model = WhisperForConditionalGeneration.from_pretrained(MODEL_ID, torch_dtype=torch.float32).eval()
    layers = len(model.model.decoder.layers)
    if part == "encoder":
        module, sample = ws.Encoder(model).eval(), ws.encoder_sample()
    else:
        module, sample = ws.Decoder(model).eval(), ws.decoder_sample(layers)
    path = os.path.join(out_dir, f"{part}.tflite")
    edge = litert_torch.convert(
        module,
        sample_kwargs=sample,
        quant_config=quant_recipes.full_fp16_recipe() if fp16 else None,
        lightweight_conversion=True,
        delete_in_memory_params=True,
    )
    edge.export(path)
    print(f"{path}: {os.path.getsize(path):,} bytes")
    return layers


def write_metadata(out_dir, layers, fp16):
    meta = {
        "model": MODEL_ID,
        "format": "convoscribe-whisper-litert-1",
        "weights": "fp16" if fp16 else "fp32",
        "layers": layers,
        "heads": ws.HEADS,
        "head_dim": ws.HEAD_DIM,
        "max_tokens": ws.MAX_TOKENS,
        "mask_neg": -100.0,
        "encoder": {
            "inputs": {"input_features": [1, ws.MEL_BINS, ws.FRAMES]},
            "outputs": ws.cross_names(layers),
        },
        "decoder": {
            "inputs": ["input_ids", "position_ids", "attention_mask"]
            + [n + "_in" for n in ws.self_names(layers)]
            + ws.cross_names(layers),
            "outputs": ["logits"] + [n + "_out" for n in ws.self_names(layers)],
        },
    }
    with open(os.path.join(out_dir, "metadata.json"), "w") as f:
        json.dump(meta, f, indent=2)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("out_dir")
    p.add_argument("--part", choices=["encoder", "decoder", "all"], default="all")
    p.add_argument("--fp32", action="store_true")
    a = p.parse_args()
    os.makedirs(a.out_dir, exist_ok=True)
    parts = ["encoder", "decoder"] if a.part == "all" else [a.part]
    for part in parts:
        layers = convert(part, a.out_dir, not a.fp32)
    write_metadata(a.out_dir, layers, not a.fp32)


if __name__ == "__main__":
    main()
