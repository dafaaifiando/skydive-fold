"""Materialize the three pinned streaming ASR weights. Needs Python 3.9+."""
from hashlib import sha256
from pathlib import Path
from tempfile import NamedTemporaryFile
from urllib.request import urlopen
import shutil

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/assets/asr_id"
BASE = "https://huggingface.co/spacewave/sherpa-onnx-streaming-zipformer2-id/resolve/4e5a13cbe3e9cd4e3775447d86178ef51759096f/"


def digest(path):
    with path.open("rb") as source:
        h = sha256()
        for block in iter(lambda: source.read(1024 * 1024), b""):
            h.update(block)
        return h.hexdigest()


def prepare():
    files = [line.split() for line in (ROOT / "SOURCE.txt").read_text(encoding="utf-8").splitlines()
             if line.endswith(".onnx")]
    if len(files) != 3:
        raise ValueError("Expected three model hashes in SOURCE.txt")
    for checksum, name in files:
        destination = ROOT / (name.split("-")[0] + ".onnx")
        if destination.exists() and digest(destination) == checksum:
            print("OK", destination.name)
            continue
        print("Downloading", destination.name, flush=True)
        with NamedTemporaryFile(dir=ROOT, delete=False) as temp:
            path = Path(temp.name)
        try:
            with urlopen(BASE + name, timeout=120) as response, path.open("wb") as target:
                shutil.copyfileobj(response, target)
            if digest(path) != checksum:
                raise ValueError("SHA-256 mismatch for " + name)
            path.replace(destination)
        finally:
            path.unlink(missing_ok=True)


if __name__ == "__main__":
    prepare()
