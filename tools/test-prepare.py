"""Exercise the laptop packager offline with tiny fixture archives and metadata."""
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import shutil
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

spec = importlib.util.spec_from_file_location("prepare", Path(__file__).with_name("prepare-full.py"))
prepare = importlib.util.module_from_spec(spec)
spec.loader.exec_module(prepare)


class PrepareTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        shutil.copy(prepare.ROOT.parent / "M42_EVALUATION.csv", root)
        self.vendor = root / "vendor"
        self.vendor.mkdir()
        override = patch.object(prepare, "ROOT", self.vendor)
        override.start()
        self.addCleanup(override.stop)

    def archive(self, model, names):
        with tarfile.open(self.vendor / (model + ".tar.bz2"), "w:bz2") as tar:
            for name in names:
                item = tarfile.TarInfo(model + "/" + name)
                item.size = 1
                tar.addfile(item, io.BytesIO(b"x"))

    def test_offline_build_inputs(self):
        self.archive(prepare.ASR, ["encoder-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.onnx",
                                   "joiner-epoch-99-avg-1.int8.onnx", "tokens.txt", "test_wavs/0.wav"])
        self.archive(prepare.TTS, ["en_US-lessac-medium.onnx", "tokens.txt", "espeak-ng-data/phondata"])
        (self.vendor / "llama.cpp/include").mkdir(parents=True)
        (self.vendor / "llama.cpp/include/llama.h").touch()
        (self.vendor / "sherpa-onnx-1.12.23.aar").touch()
        for size in ("490M", "850M"):
            model = "VisionPsy2-" + size
            names = [model + "-q4_k_m-imat.gguf", "mmproj-" + model + "-q8.gguf"]
            data = {"sha": "fixture", "siblings": [
                {"rfilename": n, "size": 4, "lfs": {"sha256": hashlib.sha256(b"GGUF").hexdigest()}}
                for n in names]}
            (self.vendor / (size + ".json")).write_text(json.dumps(data))
            if size == "490M":
                for name in names:
                    (self.vendor / name).write_bytes(b"GGUF")
        with patch.object(prepare.subprocess, "check_output", return_value=prepare.LLAMA), \
                patch.object(prepare, "urlopen", side_effect=AssertionError("Unexpected download")):
            prepare.prepare()
        with zipfile.ZipFile(self.vendor / "speech.zip") as pack:
            self.assertEqual(len(pack.namelist()), 7)
            self.assertIn("tts/espeak-ng-data/phondata", pack.namelist())
        pins = (self.vendor / "assets/models.properties").read_text()
        self.assertEqual(pins.count(".gguf="), 4)
        self.assertEqual(len((self.vendor / "assets/questions.tsv").read_text().splitlines()), 20)

    def test_corrupt_file(self):
        (self.vendor / "sample").write_bytes(b"invalid")
        with self.assertRaises(ValueError):
            prepare.fetch("", "sample", "0" * 64)


if __name__ == "__main__":
    unittest.main()
