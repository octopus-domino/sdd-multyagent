"""Compute source-policy hash using exact repository bytes, without claiming runtime admission."""
from pathlib import Path
import hashlib
import json
import subprocess

ROOT = Path(__file__).resolve().parents[2]
FILES = {
    **{name: "schemas/" + name for name in ("typed-artifact.schema.json", "artifact-bundle.schema.json",
        "validation-report.schema.json", "architecture-model.schema.json")},
    **{name: "standards/validation/" + name for name in ("policy.json", "spectral.yaml", "checkstyle.xml",
        "pmd.xml", "api-baselines.json")},
    **{name: "platform/artifact-validation/" + name for name in ("sphinx-conf.py", "graph_rules.py", "diagnostics.py", "validator.py")},
}
# Same order as validator.policy_digest(). Use the checked-out bytes, which a later image build must also use.
digest = hashlib.sha256()
for name, path in FILES.items():
    digest.update(name.encode() + b"\0" + hashlib.sha256((ROOT / path).read_bytes()).digest())
registry = json.loads((ROOT / FILES["api-baselines.json"]).read_text(encoding="utf-8"))
for service, entry in sorted(registry["baselines"].items()):
    path = ROOT / "standards/validation/baselines" / entry["file"]
    raw = hashlib.sha256(path.read_bytes()).digest()
    if raw.hex() != entry["sha256"]:
        raise RuntimeError("Baseline digest mismatch")
    digest.update(service.encode() + b"\0" + raw)
print(digest.hexdigest())
