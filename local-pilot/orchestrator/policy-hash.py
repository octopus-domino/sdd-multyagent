"""Fingerprint committed policy bytes; reject local changes except CRLF checkout conversion."""
from pathlib import Path
import hashlib
import json
import re
import subprocess

ROOT = Path(__file__).resolve().parents[2]
FILES = {
    **{name: "schemas/" + name for name in ("typed-artifact.schema.json", "artifact-bundle.schema.json",
        "validation-report.schema.json", "architecture-model.schema.json")},
    **{name: "standards/validation/" + name for name in ("policy.json", "spectral.yaml", "checkstyle.xml",
        "pmd.xml", "api-baselines.json")},
    **{name: "platform/artifact-validation/" + name for name in ("sphinx-conf.py", "graph_rules.py", "diagnostics.py", "validator.py")},
    "protocol.py": "platform/execution/protocol.py",
}


def committed_policy_hash(root=ROOT):
    """Use one pinned commit, matching the source used by git archive."""
    revision = subprocess.check_output(
        ["git", "rev-parse", "--verify", "HEAD"], cwd=root
    ).decode("ascii").strip()
    if not re.fullmatch(r"[a-f0-9]{40}", revision):
        raise RuntimeError("Invalid source revision")

    def read(path):
        original = subprocess.check_output(
            ["git", "cat-file", "blob", revision + ":" + path], cwd=root
        )
        local = (root / path).read_bytes()
        if local != original and local.replace(b"\r\n", b"\n") != original:
            raise RuntimeError("Uncommitted policy content differs: " + path)
        return original

    # Same order and raw bytes as validator.policy_digest().
    digest = hashlib.sha256()
    for name, path in FILES.items():
        digest.update(name.encode() + b"\0" + hashlib.sha256(read(path)).digest())
    registry = json.loads(read(FILES["api-baselines.json"]))
    for service, entry in sorted(registry["baselines"].items()):
        name = entry["file"]
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,79}\.json", name):
            raise RuntimeError("Invalid trusted baseline path")
        raw = hashlib.sha256(read("standards/validation/baselines/" + name)).digest()
        if raw.hex() != entry["sha256"]:
            raise RuntimeError("Baseline digest mismatch")
        digest.update(service.encode() + b"\0" + raw)
    return digest.hexdigest()


if __name__ == "__main__":
    print(committed_policy_hash())
