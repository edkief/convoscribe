---
license: mit
base_model: openai/whisper-large-v3-turbo
tags:
  - whisper
  - litert
  - tflite
  - automatic-speech-recognition
---

# Whisper Large-v3-Turbo for LiteRT (fixed shapes, fp16 weights)

OpenAI's [Whisper Large-v3-Turbo](https://huggingface.co/openai/whisper-large-v3-turbo)
converted with litert-torch for LiteRT, as used by ConvoScribe (issue
#184): the encoder for the GPU accelerator (every op runs on it), the
decoder for the CPU. Weights are stored as fp16 and activations are
float32. Both graphs have fixed shapes and follow Qualcomm AI Hub's Whisper
interface:

- `encoder.tflite`: `input_features` (1x128x3000 log-mel) ->
  `k_cache_cross_i` (1x20x64x1500) and `v_cache_cross_i` (1x20x1500x64)
  for each of the 4 decoder layers: the bytes of the decoder's 20x1x...
  cross inputs, with the batch of 1 the GPU accelerator needs.
- `decoder.tflite`: one token per call. Inputs are `input_ids` (int32 1x1),
  `position_ids` (int32 1), `attention_mask` (1x1x1x200, 0 open and -100
  closed), `k/v_cache_self_i_in` (20x1x64x199, 20x1x199x64) and the cross
  caches. Outputs are `logits` (1x51866) and `k/v_cache_self_i_out`.
  The self caches fill from the end. Each step opens mask slot `199 - n`.

`metadata.json` describes the same layout. The conversion script and a
check against transformers are in the ConvoScribe repository, under
`scripts/whisper_litert/`.

Licence: MIT, the same as the original model.
