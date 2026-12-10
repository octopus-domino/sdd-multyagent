"""Exercise actual validator containers, including failing engineering artifacts."""
import copy
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import uuid

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "platform" / "execution"))
from protocol import canonical, decode, validation_report
from sandbox import check_host, command, bounded_process, environment

FIXTURES = ROOT / "examples" / "US-DEMO-001" / "typed"


def fixture(name):
    """Load only the committed synthetic examples."""
    return json.loads((FIXTURES / name).read_text(encoding="utf-8"))


def run(image, bundle, status, label, required=(), failing_validator=None):
    """Require a bound structured report and actual expected rule outcomes."""
    raw = json.dumps(bundle, ensure_ascii=False, separators=(",", ":"))
    job = dict(requestId=str(uuid.uuid4()), runId=str(uuid.uuid4()),
               snapshotSha256="a"*64, profile="artifact-verify", files={"bundle.json": raw})
    name = "sdd-" + job["requestId"].replace("-", "")
    try:
        code, reason, output = bounded_process(command(image, name, True), canonical(job), 195)
        if reason is not None or code not in (0, 1, 2):
            print(output.decode("utf-8", errors="replace")[-6000:])
            raise RuntimeError(f"{label}: runtime exit {code}, reason={reason}")
        report = validation_report(decode(output), job)
        print(json.dumps(report, ensure_ascii=False, indent=2))
        if code != {"PASS":0,"FAIL":1,"ERROR":2}[status] or report["status"] != status:
            raise RuntimeError(f"{label}: expected {status}")
        passed = {x["ruleId"] for x in report["checks"] if x["status"] == "PASS"}
        if not set(required).issubset(passed):
            raise RuntimeError(f"{label}: missing required successful checks")
        if failing_validator and not any(x["validator"] == failing_validator and x["status"] == "FAIL" for x in report["checks"]):
            raise RuntimeError(f"{label}: expected actual failure of {failing_validator}")
    finally:
        result = subprocess.run(["/usr/bin/podman", "--remote=false", "rm", "-f", "--ignore", name],
                                env=environment(), capture_output=True, timeout=15)
        if result.returncode:
            raise RuntimeError("Cleanup not confirmed")
    print("PASS:", label)
    return report["policySha256"]


def main():
    """Positive and negative cases; fixtures are not real calculator requirements."""
    image = sys.argv[1]
    check_host(image)
    full = fixture("bundle.json")
    api = fixture("new-api.json")
    api["service"] = "calculator"
    hashes = [
        run(image, api, "PASS", "calculator NEW API", ("SCHEMA","TRC-GRAPH","TRC-SPHINX","ARCH-MODEL","API-SPECTRAL")),
        run(image, full, "PASS", "full engineering bundle", ("TRC-SPHINX","ARCH-MODEL","CODE-CHECKSTYLE","CODE-PMD","DEPLOY-SHELLCHECK")),
        run(image, fixture("invalid-dangling.json"), "FAIL", "dangling trace", failing_validator="sdd"),
    ]
    broken = copy.deepcopy(api)
    spec = json.loads(broken["artifacts"][1]["files"]["openapi.json"])
    del spec["paths"]["/status"]["get"]["responses"]["default"]
    broken["artifacts"][1]["files"]["openapi.json"] = json.dumps(spec)
    hashes.append(run(image, broken, "FAIL", "Spectral rejects absent default error", failing_validator="spectral"))
    broken = copy.deepcopy(full)
    java = next(a for a in broken["artifacts"] if a["stepId"]=="code")
    path = next(iter(java["files"]))
    java["files"][path] = java["files"][path].replace("/** Учебная функция. */", "")
    hashes.append(run(image, broken, "FAIL", "Checkstyle rejects missing Javadoc", failing_validator="checkstyle"))
    broken = copy.deepcopy(full)
    deployment = next(a for a in broken["artifacts"] if a["stepId"]=="deployment")
    path = next(iter(deployment["files"]))
    deployment["files"][path] = "#!/bin/sh\nprintf '%s\\n' $UNQUOTED\n"
    hashes.append(run(image, broken, "FAIL", "ShellCheck rejects unquoted expansion", failing_validator="shellcheck"))
    if len(set(hashes)) != 1:
        raise RuntimeError("Policy digest changed during test")
    print("SDD_VALIDATION_POLICY_SHA256=" + hashes[0])
    print("PASS: actual Artifact Validation container cases; compatibility of changed existing API remains separate")


if __name__ == "__main__":
    main()
