"""Export the pinned Meta SSCD DISC Mixup checkpoint for the imageSearch APK."""
import argparse
import hashlib
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch

SOURCE_SHA = "9f26bd4c848cc19b73d2ae92eea6e04886f61a7b764ceb7a13aeee62e6a6db56"
OUTPUT_SHA = "9e05731228993b47935908d63a22c87bdd12eb753a5b71e1a11cae525fc689f4"


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def export(source, asset_root):
    if sha256(source) != SOURCE_SHA:
        raise ValueError("Unexpected SSCD TorchScript SHA-256")
    destination = asset_root / "image-search" / "sscd-mixup-224.onnx"
    destination.parent.mkdir(parents=True, exist_ok=True)
    partial = destination.with_suffix(".part")
    try:
        torch.set_num_threads(2)
        torch.manual_seed(92)
        model = torch.jit.freeze(torch.jit.load(str(source), map_location="cpu").eval())
        pixels = torch.randn(1, 3, 224, 224)
        torch.onnx.export(model, (pixels,), str(partial), input_names=["pixel_values"],
                          output_names=["image_embeds"], opset_version=17, dynamo=False)
        session = ort.InferenceSession(str(partial), providers=["CPUExecutionProvider"])
        exported = session.run(None, {"pixel_values":pixels.numpy()})[0]
        discrepancy = np.max(np.abs(exported-model(pixels).detach().numpy()))
        if exported.shape != (1, 512) or discrepancy > 1e-5:
            raise RuntimeError(f"Unexpected export output: {exported.shape}, error {discrepancy}")
        actual = sha256(partial)
        if actual != OUTPUT_SHA:
            raise RuntimeError(f"Unexpected output SHA-256 {actual}. Reproduce with PyTorch 2.5.1+cpu.")
        partial.replace(destination)
        print(f"{destination}: SHA-256 {actual}, maximum output error {discrepancy:.8g}")
    finally:
        partial.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source",type=Path)
    parser.add_argument("asset_root",type=Path)
    args = parser.parse_args()
    export(args.source,args.asset_root)
