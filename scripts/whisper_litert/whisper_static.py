"""Whisper Large-v3-Turbo with fixed shapes for LiteRT (issue #184).

The same interface as Qualcomm's Whisper NPU build (issue #159, see
WhisperQnnSession.kt), in float32 instead of quantized, so the app's
WhisperGreedyDecoder drives either one:

- encoder: input_features (1x128x3000) -> k_cache_cross_i (20x1x64x1500)
  and v_cache_cross_i (20x1x1500x64) for each decoder layer i;
- decoder, one token per call: input_ids (int32 1x1), position_ids
  (int32 1), attention_mask (1x1x1x200, 0 open, -100 closed), the self
  caches k/v_cache_self_i_in (20x1x64x199, 20x1x199x64) and the cross
  caches -> logits (1x51866) and k/v_cache_self_i_out.

The self caches fill from the end: each step appends its key and value
after the 199 cached ones (slot 199 of the mask) and hands back the last
199, so the oldest slot drops off.
"""

import math

import torch
import torch.nn.functional as F
from torch import nn

HEADS = 20
HEAD_DIM = 64
MAX_TOKENS = 200
FRAMES = 3000
MEL_BINS = 128
ENCODED = 1500


def gelu(x):
    """Exact GELU written out: torch's own lowers to an op LiteRT cannot serialize."""
    return 0.5 * x * (1.0 + torch.erf(x * (1.0 / math.sqrt(2.0))))


class Gelu(nn.Module):
    def forward(self, x):
        return gelu(x)


def self_names(layers):
    return [f"{kv}_cache_self_{i}" for i in range(layers) for kv in ("k", "v")]


def cross_names(layers):
    return [f"{kv}_cache_cross_{i}" for i in range(layers) for kv in ("k", "v")]


class Encoder(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.encoder = model.model.encoder
        self.layers = model.model.decoder.layers
        for layer in self.encoder.layers:
            layer.activation_fn = Gelu()

    def forward(self, input_features):
        # The convolution stem calls F.gelu directly; swap it in for the trace.
        original, F.gelu = F.gelu, lambda x, approximate="none": gelu(x)
        try:
            h = self.encoder(input_features=input_features).last_hidden_state[0]  # 1500 x 1280
        finally:
            F.gelu = original
        out = {}
        for i, layer in enumerate(self.layers):
            a = layer.encoder_attn
            k = a.k_proj(h).view(ENCODED, HEADS, HEAD_DIM).permute(1, 2, 0).unsqueeze(1)
            v = a.v_proj(h).view(ENCODED, HEADS, HEAD_DIM).permute(1, 0, 2).unsqueeze(1)
            out[f"k_cache_cross_{i}"] = k
            out[f"v_cache_cross_{i}"] = v
        return out


class Decoder(nn.Module):
    def __init__(self, model):
        super().__init__()
        d = model.model.decoder
        self.embed_tokens = d.embed_tokens
        self.embed_positions = d.embed_positions
        self.layers = d.layers
        self.layer_norm = d.layer_norm

    def forward(self, input_ids, position_ids, attention_mask, **caches):
        x = self.embed_tokens(input_ids) + F.embedding(position_ids, self.embed_positions.weight).unsqueeze(0)
        mask = attention_mask.view(1, 1, MAX_TOKENS)
        out = {}
        for i, layer in enumerate(self.layers):
            r = x
            h = layer.self_attn_layer_norm(x)
            a = layer.self_attn
            q = (a.q_proj(h) * a.scaling).view(HEADS, 1, HEAD_DIM)
            k = a.k_proj(h).view(HEADS, HEAD_DIM, 1)
            v = a.v_proj(h).view(HEADS, 1, HEAD_DIM)
            keys = torch.cat([caches[f"k_cache_self_{i}_in"].view(HEADS, HEAD_DIM, MAX_TOKENS - 1), k], dim=2)
            values = torch.cat([caches[f"v_cache_self_{i}_in"].view(HEADS, MAX_TOKENS - 1, HEAD_DIM), v], dim=1)
            p = F.softmax(torch.bmm(q, keys) + mask, dim=-1)
            x = r + a.out_proj(torch.bmm(p, values).view(1, 1, HEADS * HEAD_DIM))
            out[f"k_cache_self_{i}_out"] = keys[:, :, 1:].unsqueeze(1)
            out[f"v_cache_self_{i}_out"] = values[:, 1:, :].unsqueeze(1)

            r = x
            h = layer.encoder_attn_layer_norm(x)
            c = layer.encoder_attn
            q = (c.q_proj(h) * c.scaling).view(HEADS, 1, HEAD_DIM)
            kx = caches[f"k_cache_cross_{i}"].view(HEADS, HEAD_DIM, ENCODED)
            vx = caches[f"v_cache_cross_{i}"].view(HEADS, ENCODED, HEAD_DIM)
            p = F.softmax(torch.bmm(q, kx), dim=-1)
            x = r + c.out_proj(torch.bmm(p, vx).view(1, 1, HEADS * HEAD_DIM))

            r = x
            h = layer.final_layer_norm(x)
            x = r + layer.fc2(gelu(layer.fc1(h)))
        x = self.layer_norm(x)
        out["logits"] = F.linear(x, self.embed_tokens.weight).view(1, -1)
        return out


def encoder_sample():
    return {"input_features": torch.zeros(1, MEL_BINS, FRAMES)}


def decoder_sample(layers):
    s = {
        "input_ids": torch.zeros(1, 1, dtype=torch.int32),
        "position_ids": torch.zeros(1, dtype=torch.int32),
        "attention_mask": torch.full((1, 1, 1, MAX_TOKENS), -100.0),
    }
    for i in range(layers):
        s[f"k_cache_self_{i}_in"] = torch.zeros(HEADS, 1, HEAD_DIM, MAX_TOKENS - 1)
        s[f"v_cache_self_{i}_in"] = torch.zeros(HEADS, 1, MAX_TOKENS - 1, HEAD_DIM)
    for i in range(layers):
        s[f"k_cache_cross_{i}"] = torch.zeros(HEADS, 1, HEAD_DIM, ENCODED)
        s[f"v_cache_cross_{i}"] = torch.zeros(HEADS, 1, ENCODED, HEAD_DIM)
    return s
