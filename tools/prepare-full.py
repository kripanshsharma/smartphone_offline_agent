"""Prepare a full developer build and the files to transfer separately to Android."""
import csv
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tarfile
from urllib.request import urlopen
import zipfile

ROOT = Path(__file__).resolve().parents[1] / "vendor"
LLAMA = "79513e8fbb9d1d668b5d5f085789576aa077b061"
RELEASES = "https://github.com/k2-fsa/sherpa-onnx/releases/download/"
ASR = "sherpa-onnx-zipformer-small-en-2023-06-26"
TTS = "vits-piper-en_US-lessac-medium"


def fetch(url, name, digest=None):
    dest = ROOT / name
    if not dest.exists():
        print("Fetching", name, flush=True)
        part = dest.with_suffix(dest.suffix + ".part")
        with urlopen(url, timeout=120) as response, part.open("wb") as out:
            shutil.copyfileobj(response, out)
        if digest and sha256(part) != digest:
            raise ValueError(f"Digest mismatch for {name}")
        part.replace(dest)
    if digest and sha256(dest) != digest:
        raise ValueError(f"Remove mismatched file {dest} before retrying")
    return dest


def sha256(path):
    with path.open("rb") as src:
        digest = hashlib.sha256()
        for block in iter(lambda: src.read(1024 * 1024), b""):
            digest.update(block)
        return digest.hexdigest()


def speech_pack():
    files = {
        f"{ASR}/encoder-epoch-99-avg-1.int8.onnx": "asr/encoder.onnx",
        f"{ASR}/decoder-epoch-99-avg-1.onnx": "asr/decoder.onnx",
        f"{ASR}/joiner-epoch-99-avg-1.int8.onnx": "asr/joiner.onnx",
        f"{ASR}/tokens.txt": "asr/tokens.txt",
        f"{TTS}/en_US-lessac-medium.onnx": "tts/voice.onnx",
        f"{TTS}/tokens.txt": "tts/tokens.txt",
    }
    pack = ROOT / "speech.zip"
    with zipfile.ZipFile(pack, "w") as out:
        for tag, model in [("asr-models", ASR), ("tts-models", TTS)]:
            archive = fetch(f"{RELEASES}{tag}/{model}.tar.bz2", model + ".tar.bz2")
            with tarfile.open(archive) as tar:
                for item in tar:
                    name = item.name.removeprefix("./")
                    target = files.get(name)
                    if name.startswith(TTS + "/espeak-ng-data/"):
                        target = "tts/" + name.split("/", 1)[1]
                    if target and item.isfile() and ".." not in target.split("/"):
                        with tar.extractfile(item) as src, out.open(target, "w") as dest:
                            shutil.copyfileobj(src, dest)
        if not set(files.values()).issubset(out.namelist()) or not any("espeak-ng-data/" in n for n in out.namelist()):
            raise ValueError("Unexpected speech release contents")
    return pack


def prepare():
    (ROOT / "assets").mkdir(parents=True, exist_ok=True)
    with (ROOT.parent / "M42_EVALUATION.csv").open() as worksheet:
        rows = list(csv.DictReader(worksheet))
    (ROOT / "assets/questions.tsv").write_text("".join(
        row["case_id"] + "\t" + row["question"] + "\n" for row in rows))
    src = ROOT / "llama.cpp"
    if not src.exists():
        subprocess.run(["git", "init", str(src)], check=True)
    if not (src / "include/llama.h").exists():
        subprocess.run(["git", "fetch", "--depth=1", "https://github.com/ggml-org/llama.cpp.git", LLAMA], cwd=src, check=True)
        subprocess.run(["git", "checkout", "--detach", LLAMA], cwd=src, check=True)
    if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=src, text=True).strip() != LLAMA:
        raise ValueError("Wrong llama.cpp revision")
    aar = "sherpa-onnx-1.12.23.aar"
    fetch(RELEASES + "v1.12.23/" + aar, aar)
    pack = speech_pack()
    pins = [f"speech.zip={pack.stat().st_size}:{sha256(pack)}"]
    for size in ("490M", "850M"):
        model = "VisionPsy2-" + size
        repo = "qvac/" + model + "-GGUF"
        metadata = json.loads(fetch(f"https://huggingface.co/api/models/{repo}?blobs=true", size + ".json").read_text())
        revision = metadata["sha"]
        pins.append(f"# {repo}@{revision}")
        for name in [model + "-q4_k_m-imat.gguf", "mmproj-" + model + "-q8.gguf"]:
            entry = next(item for item in metadata["siblings"] if item["rfilename"] == name)
            digest = entry["lfs"]["sha256"]
            pins.append(f"{name}={entry['size']}:{digest}")
            if size == "490M":
                fetch(f"https://huggingface.co/{repo}/resolve/{revision}/{name}", name, digest)
            else:
                print("Optional upgrade:", f"https://huggingface.co/{repo}/resolve/{revision}/{name}")
    (ROOT / "assets/models.properties").write_text("\n".join(pins) + "\n")


if __name__ == "__main__":
    prepare()
