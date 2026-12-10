"""The image build's asset fetch (trainer/fetch_assets.py), with a fake network.

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import hashlib
import importlib.util
import io
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import trainer_support as ts


def _load():
    spec = importlib.util.spec_from_file_location("breaker_fetch_assets", ts.TRAINER / "fetch_assets.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


FETCH = _load()
TOP = "icefall-kws-zipformer-gigaspeech-20240219"
URL = "https://example.invalid/base.tar.gz"


def _sha(b):
    return hashlib.sha256(b).hexdigest()


def _tar_gz(members):
    raw = io.BytesIO()
    with tarfile.open(fileobj=raw, mode="w:gz") as tar:
        for name, data, kind in members:
            info = tarfile.TarInfo(f"{TOP}/{name}")
            if kind == "link":
                info.type = tarfile.SYMTYPE
                info.linkname = "/etc/passwd"
                tar.addfile(info)
            else:
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))
    return raw.getvalue()


class FetchAssetsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.ckpt = b"checkpoint-bytes"
        self.tokens = ts.tokens_text().encode()
        self.model_py = b"# recipe model\n" * 20
        self.archive = _tar_gz([
            ("exp/pretrained.pt", self.ckpt, "file"),
            ("data/lang_bpe_500/tokens.txt", self.tokens, "file"),
            ("exp/other.txt", b"not wanted", "file"),
        ])
        self.net = {}
        self.write_pins()

    def tearDown(self):
        self._tmp.cleanup()

    def write_pins(self, archive=None):
        archive = self.archive if archive is None else archive
        self.net[URL] = archive
        self.net[f"https://raw.githubusercontent.com/k2-fsa/icefall/{ts.COMMIT}/egs/x/zipformer/model.py"] = self.model_py
        (self.root / "pins.toml").write_text(f"""
[base_model]
url = "{URL}"
archive_size = {len(archive)}
archive_sha256 = "{_sha(archive)}"
files = [
  {{ path = "pretrained.pt", from = "exp/pretrained.pt", sha256 = "{_sha(self.ckpt)}", size = {len(self.ckpt)} }},
  {{ path = "tokens.txt", from = "data/lang_bpe_500/tokens.txt", sha256 = "{_sha(self.tokens)}", size = {len(self.tokens)} }},
]
[icefall]
repository = "https://github.com/k2-fsa/icefall"
commit = "{ts.COMMIT}"
upstream_folder = "egs/x/zipformer"
files = [
  {{ path = "zipformer/model.py", sha256 = "{_sha(self.model_py)}", size = {len(self.model_py)} }},
]
""")

    def get(self, url, limit):
        body = self.net[url]
        if len(body) > limit:
            raise FETCH.FetchError("a download is larger than its pin")
        return body

    def run_fetch(self):
        FETCH.fetch(self.root / "pins.toml", self.root / "recipe", self.root / "base", get=self.get)

    def test_every_pinned_file_is_fetched_checked_and_nothing_else_is_taken(self):
        self.run_fetch()
        self.assertEqual(self.ckpt, (self.root / "base" / "pretrained.pt").read_bytes())
        self.assertEqual(self.tokens, (self.root / "base" / "tokens.txt").read_bytes())
        self.assertEqual(self.model_py, (self.root / "recipe" / "zipformer" / "model.py").read_bytes())
        self.assertEqual({"pretrained.pt", "tokens.txt"}, {p.name for p in (self.root / "base").iterdir()})

    def test_a_swapped_archive_is_refused(self):
        self.net[URL] = self.archive[:-1] + bytes([self.archive[-1] ^ 1])
        with self.assertRaises(FETCH.FetchError) as caught:
            self.run_fetch()
        self.assertIn("sha256", str(caught.exception))
        self.assertFalse((self.root / "base").exists())

    def test_a_larger_download_is_refused_without_reading_past_the_pin(self):
        self.net[URL] = self.archive + b"x"
        with self.assertRaises(FETCH.FetchError):
            self.run_fetch()

    def test_a_swapped_recipe_file_is_refused(self):
        key = next(k for k in self.net if k.endswith("model.py"))
        self.net[key] = self.model_py.replace(b"model", b"modxl")
        with self.assertRaises(FETCH.FetchError):
            self.run_fetch()

    def test_a_pinned_name_that_is_a_link_in_the_archive_is_refused(self):
        bad = _tar_gz([("exp/pretrained.pt", None, "link"), ("data/lang_bpe_500/tokens.txt", self.tokens, "file")])
        self.write_pins(archive=bad)
        with self.assertRaises(FETCH.FetchError) as caught:
            self.run_fetch()
        self.assertIn("not one regular file", str(caught.exception))

    def test_an_archive_without_a_pinned_file_is_refused(self):
        self.write_pins(archive=_tar_gz([("exp/pretrained.pt", self.ckpt, "file")]))
        with self.assertRaises(FETCH.FetchError) as caught:
            self.run_fetch()
        self.assertIn("lacks", str(caught.exception))

    def test_a_planted_file_is_never_overwritten(self):
        (self.root / "base").mkdir()
        (self.root / "base" / "pretrained.pt").write_bytes(b"planted")
        with self.assertRaises(FileExistsError):
            self.run_fetch()

    def test_only_https_is_fetched(self):
        with self.assertRaises(FETCH.FetchError):
            FETCH.http_get("http://example.invalid/x", 10)

    def test_http_get_returns_a_download_of_exactly_the_limit(self):
        # Lower boundary: exactly `limit` bytes must RETURN the data, not raise.
        # This pins the size check as strictly greater (out.tell() > limit at
        # fetch_assets.py:50); a future `>=` would make this test fail here. The
        # fake is a BytesIO -- a context manager whose read(CHUNK) returns the
        # bytes then b"", exactly as http_get uses urlopen's response.
        body = b"x" * 10
        with mock.patch.object(FETCH.urllib.request, "urlopen", return_value=io.BytesIO(body)):
            self.assertEqual(body, FETCH.http_get("https://example.invalid/pin", 10))

    def test_http_get_refuses_a_download_one_byte_over_the_limit(self):
        # Upper boundary: limit + 1 bytes must raise, by name. THIS is the test that
        # goes RED when the size check in http_get is deleted. The fake is a BytesIO
        # (context manager, read -> bytes then b""); the URL is https so the scheme
        # guard at fetch_assets.py:41 does not fire before the size check. The
        # exception type AND its message are asserted, so a wrong exception cannot
        # pass as the right one.
        body = b"x" * 11
        with mock.patch.object(FETCH.urllib.request, "urlopen", return_value=io.BytesIO(body)):
            with self.assertRaises(FETCH.FetchError) as caught:
                FETCH.http_get("https://example.invalid/pin", 10)
        self.assertIn("a download is larger than its pin", str(caught.exception))

    def test_the_shipped_pins_name_real_upstream_paths(self):
        import tomllib

        data = tomllib.loads((ts.TRAINER / "pins.toml").read_text())
        urls = [FETCH.recipe_url(data["icefall"], e) for e in data["icefall"]["files"]]
        self.assertIn(
            "https://raw.githubusercontent.com/k2-fsa/icefall/094d213e512b4893e0f8f3b83e9eeee6f56b129a/egs/librispeech/ASR/transducer_stateless/encoder_interface.py",
            urls,
        )
        self.assertIn(
            "https://raw.githubusercontent.com/k2-fsa/icefall/094d213e512b4893e0f8f3b83e9eeee6f56b129a/egs/librispeech/ASR/zipformer/zipformer.py",
            urls,
        )


if __name__ == "__main__":
    unittest.main()
