"""Whisper Large-v3-Turbo with fixed shapes for LiteRT (issue #184).

The same interface as Qualcomm's Whisper NPU build (issue #159, see
WhisperQnnSession.kt), in float32 instead of quantized, so the app's
WhisperGreedyDecoder drives either one:

- encoder: input_features (1x128x3000) -> k_cache_cross_i (1x20x64x1500)
  and v_cache_cross_i (1x20x1500x64) for each decoder layer i, the bytes
  of the decoder's 20x1x64x1500 and 20x1x1500x64 inputs (the GPU
  delegate needs a batch of 1);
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

from layout import ENCODED, FRAMES, HEAD_DIM, HEADS, MAX_TOKENS, MEL_BINS


def gelu(x):
    """Exact GELU written out: torch's own lowers to an op LiteRT cannot serialize."""
    return 0.5 * x * (1.0 + torch.erf(x * (1.0 / math.sqrt(2.0))))


def self_names(layers):
    return [f"{kv}_cache_self_{i}" for i in range(layers) for kv in ("k", "v")]


def cross_names(layers):
    return [f"{kv}_cache_cross_{i}" for i in range(layers) for kv in ("k", "v")]


def layer_norm(x, norm):
    """nn.LayerNorm written out with keepdim: the converter's own lowering
    goes through a 1500-long vector, which the GPU delegate reads as a
    batch of 1500."""
    d = x - x.mean(-1, keepdim=True)
    return d * torch.rsqrt((d * d).mean(-1, keepdim=True) + norm.eps) * norm.weight + norm.bias


class Encoder(nn.Module):
    """The encoder written out so that LiteRT's GPU delegate takes all of it.

    The delegate keeps only the largest run of ops it supports, so one op
    it refuses per layer leaves almost the whole encoder on the CPU (the
    first build ran 68 of its 2911 ops on the GPU), and it reads the
    first of a tensor's dimensions as a batch, which must be 1 everywhere.
    transformers' own forward broke both rules, through the converter:

    - fully connected layers on 1x1500x1280 return 1500x1280, and the
      residual add of the two is a broadcast the delegate refuses (it
      broadcasts across ranks only in a few shapes);
    - the query scaling was applied to q_proj's weights at run time,
      leaving fully connected layers with runtime weights, refused;
    - matmul, scaled_dot_product_attention and nn.LayerNorm go through
      20x..., 20x... and 1500-long tensors: batches of 20 and 1500.

    So the hidden state is 1x1x1500x1280 throughout (fully connected
    layers keep a 4D shape), the scaling is folded into q_proj's weights
    before the trace, attention uses einsum (a batch matmul over
    1x20x1500x64), layer norms are written out with keepdim, and the
    cross caches come out as 1x20x... (the bytes of the decoder's
    20x1x... inputs).
    """

    def __init__(self, model):
        super().__init__()
        e = model.model.encoder
        self.conv1, self.conv2 = e.conv1, e.conv2
        self.positions = nn.Parameter(e.embed_positions.weight[:ENCODED].detach().clone().unsqueeze(0), requires_grad=False)
        self.layers = e.layers
        self.layer_norm = e.layer_norm
        self.cross = model.model.decoder.layers
        with torch.no_grad():
            for layer in self.layers:
                a = layer.self_attn
                a.q_proj.weight.mul_(a.scaling)
                a.q_proj.bias.mul_(a.scaling)

    def forward(self, input_features):
        x = gelu(self.conv1(input_features))
        x = gelu(self.conv2(x))  # 1 x 1280 x 1500
        h = (x.transpose(1, 2) + self.positions).view(1, 1, ENCODED, HEADS * HEAD_DIM)
        for layer in self.layers:
            y = layer_norm(h, layer.self_attn_layer_norm)
            a = layer.self_attn
            q = a.q_proj(y).view(1, ENCODED, HEADS, HEAD_DIM).permute(0, 2, 1, 3)  # 1 x 20 x 1500 x 64
            k = a.k_proj(y).view(1, ENCODED, HEADS, HEAD_DIM).permute(0, 2, 1, 3)
            v = a.v_proj(y).view(1, ENCODED, HEADS, HEAD_DIM).permute(0, 2, 1, 3)
            p = F.softmax(torch.einsum("bhtd,bhsd->bhts", q, k), dim=-1)
            # 1 x 1500 x 1 x 1280, not 1 x 1 x 1500 x 1280: the converter
            # folds the latter reshape into out_proj, which then returns
            # 1500 x 1280.
            o = torch.einsum("bhts,bhsd->bhtd", p, v).permute(0, 2, 1, 3).reshape(1, ENCODED, 1, HEADS * HEAD_DIM)
            h = h + a.out_proj(o).view(1, 1, ENCODED, HEADS * HEAD_DIM)
            h = h + layer.fc2(gelu(layer.fc1(layer_norm(h, layer.final_layer_norm))))
        h = layer_norm(h, self.layer_norm)
        out = {}
        for i, layer in enumerate(self.cross):
            a = layer.encoder_attn
            out[f"k_cache_cross_{i}"] = a.k_proj(h).view(1, ENCODED, HEADS, HEAD_DIM).permute(0, 2, 3, 1)
            out[f"v_cache_cross_{i}"] = a.v_proj(h).view(1, ENCODED, HEADS, HEAD_DIM).permute(0, 2, 1, 3)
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
