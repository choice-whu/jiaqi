"""Download the exact ONNX export and tokenizer recognized by the worker."""
import hashlib
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parents[1] / "artifacts/bge"
URL = "https://huggingface.co/Xenova/bge-small-zh-v1.5/resolve/75c43b069aac4d136ba6bc1122f995fedcfd2781/"
FILES = {
    "onnx/model_quantized.onnx": "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc",
    "tokenizer.json": "48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26",
}


def install():
    ROOT.mkdir(parents=True, exist_ok=True)
    for file, expected in FILES.items():
        dest = ROOT / Path(file).name
        if not dest.exists() or hashlib.sha256(dest.read_bytes()).hexdigest() != expected:
            res = requests.get(URL + file, timeout=90)
            res.raise_for_status()
            if hashlib.sha256(res.content).hexdigest() != expected:
                raise ValueError(f"Checksum mismatch for {file}")
            tmp = dest.with_suffix(".partial")
            tmp.write_bytes(res.content)
            tmp.replace(dest)
        print(dest.name, "SHA-256 verified")


if __name__ == "__main__":
    install()
