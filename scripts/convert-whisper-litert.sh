#!/usr/bin/env bash
# Convert Whisper Large-v3-Turbo to LiteRT for the GPU (issue #184) and
# check it, ready to upload:
#
#   bash scripts/convert-whisper-litert.sh [OUT_DIR]
#
# Writes encoder.tflite, decoder.tflite, metadata.json, README.md (the
# model card) and SHA256SUMS to OUT_DIR (default dist/whisper-litert),
# then prints the sizes ModelCatalog.WHISPER_GPU must list. Needs about
# 14 GB of free memory: the encoder and the decoder are converted in
# separate processes. The Python environment lives in
# $WHISPER_LITERT_VENV (default $CONVOSCRIBE_TOOLCHAIN/whisper-litert-venv,
# or /tmp/whisper-litert-venv without a toolchain).
set -euo pipefail

repo="$(cd "$(dirname "$0")/.." && pwd)"
here="$repo/scripts/whisper_litert"
out="${1:-$repo/dist/whisper-litert}"
venv="${WHISPER_LITERT_VENV:-${CONVOSCRIBE_TOOLCHAIN:-/tmp}/whisper-litert-venv}"
clip_url="https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06/resolve/main/test_wavs/0.wav"
expected="Ask not what your country can do for you. Ask what you can do for your country."

if [[ ! -x "$venv/bin/python" ]]; then
  python3 -m venv "$venv"
  "$venv/bin/pip" install -q --upgrade pip
fi
"$venv/bin/pip" install -q -r "$here/requirements.txt"

mkdir -p "$out"
cd "$here"
"$venv/bin/python" convert.py "$out" --part encoder
"$venv/bin/python" convert.py "$out" --part decoder
# The encoder runs on the GPU; the decoder runs on the CPU (see
# WhisperLiteRtSession.kt), so only the encoder must suit the delegate.
"$venv/bin/python" gpu_check.py "$out/encoder.tflite"

clip="$(mktemp --suffix=.wav)"
trap 'rm -f "$clip"' EXIT
curl -sfL -o "$clip" "$clip_url"
"$venv/bin/python" verify.py "$out" "$clip" --expect "$expected"

cp "$here/MODEL_CARD.md" "$out/README.md"
(cd "$out" && sha256sum encoder.tflite decoder.tflite metadata.json > SHA256SUMS)
echo "Sizes for ModelCatalog.WHISPER_GPU:"
(cd "$out" && stat -c '  %n %s' encoder.tflite decoder.tflite metadata.json)
