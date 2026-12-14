"""Regression tests for the Windows/Linux source-policy fingerprint."""
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

spec = importlib.util.spec_from_file_location(
    "policy_hash", Path(__file__).with_name("policy-hash.py"))
policy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(policy)


class PolicyHashTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.git("init", "-q")
        self.git("config", "core.autocrlf", "false")
        self.git("config", "user.email", "test@example.invalid")
        self.git("config", "user.name", "Synthetic test")
        baseline = b'{"openapi":"3.0.0"}\n'
        self.write("standards/validation/baselines/sample.json", baseline)
        for name, path in policy.FILES.items():
            raw = b"synthetic policy\n"
            if name == "api-baselines.json":
                raw = (json.dumps({"baselines": {"sample": {
                    "file": "sample.json", "sha256": hashlib.sha256(baseline).hexdigest()
                }}}) + "\n").encode()
            self.write(path, raw)
        self.git("add", ".")
        self.git("commit", "-qm", "Synthetic policy")

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root)

    def write(self, name, raw):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(raw)

    def test_exact_and_crlf(self):
        expected = policy.committed_policy_hash(self.root)
        digest = hashlib.sha256()
        for name, path in policy.FILES.items():
            raw = (self.root / path).read_bytes()
            digest.update(name.encode() + b"\0" + hashlib.sha256(raw).digest())
            self.write(path, raw.replace(b"\n", b"\r\n"))
        baseline = (self.root / "standards/validation/baselines/sample.json").read_bytes()
        digest.update(b"sample\0" + hashlib.sha256(baseline).digest())
        self.write("standards/validation/baselines/sample.json", baseline.replace(b"\n", b"\r\n"))
        self.assertEqual(expected, digest.hexdigest())
        self.assertEqual(expected, policy.committed_policy_hash(self.root))

    def test_windows_archive_requires_protocol_lf(self):
        attributes = (policy.ROOT / ".gitattributes").read_bytes()
        self.write(".gitattributes", attributes)
        self.git("add", ".gitattributes")
        self.git("commit", "-qm", "Exact policy archive attributes")
        expected = policy.committed_policy_hash(self.root)
        for setting in ("true", "false", "input"):
            self.git("config", "core.autocrlf", setting)
            self.assertEqual(expected, policy.committed_policy_hash(self.root, check_export=True))
        self.write(".gitattributes", attributes + b"\n/platform/execution/protocol.py text eol=crlf\n")
        self.git("add", ".gitattributes")
        self.git("commit", "-qm", "Simulate incorrect Windows export")
        with self.assertRaisesRegex(RuntimeError, "archive differs from Git: platform/execution/protocol.py"):
            policy.committed_policy_hash(self.root, check_export=True)

    def test_local_change_rejected(self):
        path = policy.FILES["checkstyle.xml"]
        self.write(path, b"changed policy\n")
        with self.assertRaisesRegex(RuntimeError, "Uncommitted policy content differs"):
            policy.committed_policy_hash(self.root)
        self.git("add", path)
        with self.assertRaisesRegex(RuntimeError, "Uncommitted policy content differs"):
            policy.committed_policy_hash(self.root)

    def test_committed_baseline_mismatch_rejected(self):
        self.write("standards/validation/baselines/sample.json", b"changed baseline\n")
        self.git("add", ".")
        self.git("commit", "-qm", "Invalid baseline")
        with self.assertRaisesRegex(RuntimeError, "Baseline digest mismatch"):
            policy.committed_policy_hash(self.root)


if __name__ == "__main__":
    unittest.main()
