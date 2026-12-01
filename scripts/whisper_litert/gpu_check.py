"""Check a graph keeps to what LiteRT's GPU delegate needs (issue #184).

  python gpu_check.py MODEL.tflite

The delegate runs only the largest run of ops it supports, and gives up
on a graph whose tensors do not all share one batch (the first
dimension). Both failures are silent on the phone: the model still runs,
on the CPU. The first Whisper GPU build ran 68 of its encoder's 2911
ops on the GPU and was 12-15 times slower than the CPU build. This
catches the two ways that happened, on the host:

- an op output whose first dimension is not 1;
- an elementwise op on inputs of different ranks (the delegate
  broadcasts across ranks only in a few shapes).

Exits non-zero, listing the offending ops, when it finds any.
"""

import sys

from ai_edge_litert.interpreter import Interpreter

ELEMENTWISE = {"ADD", "SUB", "MUL", "DIV", "SQUARED_DIFFERENCE", "MAXIMUM", "MINIMUM"}


def problems(path):
    it = Interpreter(model_path=path)
    tensors = {t["index"]: t for t in it.get_tensor_details()}
    found = []
    for i, op in enumerate(it._get_ops_details()):
        name = op["op_name"]
        if name == "DEQUANTIZE":  # constant weights, folded by the delegate
            continue
        for t in op["outputs"]:
            shape = [int(d) for d in tensors[t]["shape"]]
            if shape and shape[0] != 1:
                found.append(f"op {i} {name}: output {shape} has a batch of {shape[0]}")
        if name in ELEMENTWISE:
            shapes = [[int(d) for d in tensors[t]["shape"]] for t in op["inputs"] if t >= 0]
            ranks = {len(s) for s in shapes if len(s) > 1}
            if len(ranks) > 1:
                found.append(f"op {i} {name}: broadcasts {shapes[0]} with {shapes[1]}")
    return found


def main():
    path = sys.argv[1]
    found = problems(path)
    for line in found:
        print(line)
    if found:
        print(f"{path}: {len(found)} op(s) the GPU delegate would not take", file=sys.stderr)
        sys.exit(1)
    print(f"{path}: fit for the GPU delegate")


if __name__ == "__main__":
    main()
