"""Greedy decoding over the fixed-shape decoder, as WhisperGreedyDecoder.kt does it."""

import numpy as np

from whisper_static import MAX_TOKENS

MASK_NEG = -100.0
EOT = 50257
SOT = 50258
FIRST_LANGUAGE = 50259
TRANSCRIBE = 50360
NO_TIMESTAMPS = 50364


def prompt(language_index=0):
    """Start, <|en|> by default, transcribe, no timestamps."""
    return [SOT, FIRST_LANGUAGE + language_index, TRANSCRIBE, NO_TIMESTAMPS]


def decode(prompt_ids, step):
    """step(token, position, mask) -> logits; it carries the self caches."""
    mask = np.full((1, 1, 1, MAX_TOKENS), MASK_NEG, dtype=np.float32)
    out = []
    token = prompt_ids[0]
    for n in range(MAX_TOKENS - 1):
        mask[0, 0, 0, MAX_TOKENS - n - 1] = 0.0
        logits = step(token, n, mask)
        if n < len(prompt_ids) - 1:
            token = prompt_ids[n + 1]
            continue
        nxt = int(np.argmax(logits))
        if nxt == EOT:
            break
        out.append(nxt)
        token = nxt
    return out
