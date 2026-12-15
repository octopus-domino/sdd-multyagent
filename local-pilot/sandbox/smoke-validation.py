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


def run(image, bundle, status, label, required=(), failing_validator=None, forbidden=()):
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
        if any(c["validator"] in forbidden for c in report["checks"]):
            raise RuntimeError(f"{label}: unrelated specialized validator was invoked")
        if failing_validator and not any(x["validator"] == failing_validator and x["status"] == "FAIL" for x in report["checks"]):
            raise RuntimeError(f"{label}: expected actual failure of {failing_validator}")
    finally:
        result = subprocess.run(["/usr/bin/podman", "--remote=false", "rm", "-f", "--ignore", name],
                                env=environment(), capture_output=True, timeout=15)
        if result.returncode:
            raise RuntimeError("Cleanup not confirmed")
    print("PASS:", label)
    return report["policySha256"]


def split_bundle(source):
    """Split only trusted test fixtures, never transform or approve a real run."""
    bundle = copy.deepcopy(source)
    architecture = bundle["artifacts"][1]
    def part(step, kinds, files, change="NONE"):
        return dict(schemaVersion="1.0", stepId=step, title=step, summary="Synthetic split fixture",
                    nodes=[n for n in architecture["nodes"] if n["kind"] in kinds],
                    files={k:v for k,v in architecture["files"].items() if k in files}, apiChange=change)
    adr=part("architecture", {"ADR"}, set())
    model=part("architecture-model", {"ARCH_MODEL"}, {"architecture-model.json"})
    api=part("api", {"INTERFACE"}, {"openapi.json"}, architecture["apiChange"])
    if api["apiChange"]=="NONE":
        api["nodes"]=[dict(id="API_NONE_001",kind="REVIEW",title="No API change",
                          statement="Synthetic no-change decision",links=[adr["nodes"][0]["id"],model["nodes"][0]["id"]])]
    bundle["artifacts"][1:2]=[adr,model,api]
    bundle["schemaVersion"]="2.0"
    if bundle["expectedStep"]=="architecture":
        bundle["expectedStep"]="api"
    return bundle


def prefix(bundle, step):
    candidate=copy.deepcopy(bundle)
    index=next(i for i,a in enumerate(candidate["artifacts"]) if a["stepId"]==step)
    candidate["artifacts"]=candidate["artifacts"][:index+1]
    candidate["expectedStep"]=step
    return candidate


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
    # A clean report used to append a human-readable success line to [] on stdout.
    clean = copy.deepcopy(api)
    spec = json.loads(clean["artifacts"][1]["files"]["openapi.json"])
    spec["tags"] = [{"name": "Status"}]
    spec["paths"]["/status"]["get"]["tags"] = ["Status"]
    # Same size as the CALC6 file. Keep the clean Spectral probe and exercise the real schema.
    spec["info"]["description"] = ""
    spec["info"]["description"] = "x" * (12459 - len(json.dumps(spec)))
    clean["artifacts"][1]["files"]["openapi.json"] = json.dumps(spec)
    if len(clean["artifacts"][1]["files"]["openapi.json"]) != 12459:
        raise RuntimeError("Unexpected OpenAPI capacity probe size")
    hashes.append(run(image, clean, "PASS", "Spectral clean JSON output", ("API-SPECTRAL",)))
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
    v2=split_bundle(api)
    unrelated=("spectral","checkstyle","pmd","shellcheck","oasdiff")
    hashes.append(run(image,prefix(v2,"requirements"),"PASS","v2 requirements without code or API linters",("TRC-SPHINX",),forbidden=unrelated))
    hashes.append(run(image,prefix(v2,"architecture"),"PASS","v2 independent ADR",("TRC-SPHINX",),forbidden=unrelated))
    hashes.append(run(image,prefix(v2,"architecture-model"),"PASS","v2 independent model",("ARCH-MODEL",),forbidden=unrelated))
    hashes.append(run(image,v2,"PASS","v2 independent API",("API-MODEL-LINK","API-SPECTRAL"),forbidden=("checkstyle","pmd","shellcheck","oasdiff")))
    broken=copy.deepcopy(v2)
    spec=json.loads(broken["artifacts"][-1]["files"]["openapi.json"])
    del spec["paths"]["/status"]["get"]["responses"]["default"]
    broken["artifacts"][-1]["files"]["openapi.json"]=json.dumps(spec)
    hashes.append(run(image,broken,"FAIL","v2 API default failure",failing_validator="spectral"))
    mismatch=copy.deepcopy(v2)
    model=json.loads(mismatch["artifacts"][2]["files"]["architecture-model.json"])
    model["interfaces"][0]["operationId"]="differentOperation"
    mismatch["artifacts"][2]["files"]["architecture-model.json"]=json.dumps(model)
    hashes.append(run(image,mismatch,"FAIL","v2 model/API operation mismatch",failing_validator="sdd",forbidden=("spectral",)))
    v2full=split_bundle(full)
    for step,required,forbidden in (
        ("code",("CODE-CHECKSTYLE","CODE-PMD"),("spectral","shellcheck","oasdiff")),
        ("automated-tests",("CODE-CHECKSTYLE","CODE-PMD"),("spectral","shellcheck","oasdiff")),
        ("deployment",("DEPLOY-SHELLCHECK",),("spectral","checkstyle","pmd","oasdiff")),
        ("release-review",("TRC-SPHINX",),unrelated)):
        hashes.append(run(image,prefix(v2full,step),"PASS","v2 "+step,required,forbidden=forbidden))
    # Product BPMN can decompose the approved requirements before designing the implementation.
    v3=copy.deepcopy(full)
    v3["schemaVersion"]="3.0"
    v3["expectedStep"]="implementation-plan"
    v3["artifacts"]=[a for a in v3["artifacts"] if a["stepId"] in ("requirements","implementation-plan")]
    for node in v3["artifacts"][-1]["nodes"]:
        node["role"]="developer"
        node["artifactType"]="code"
    hashes.append(run(image,v3,"PASS","v3 decomposition before design",("SCHEMA","TRC-GRAPH","TRC-SPHINX"),forbidden=unrelated))
    broken=copy.deepcopy(v3)
    del broken["artifacts"][-1]["nodes"][0]["role"]
    hashes.append(run(image,broken,"FAIL","v3 decomposition missing role",failing_validator="sdd"))
    if len(set(hashes)) != 1:
        raise RuntimeError("Policy digest changed during test")
    print("SDD_VALIDATION_POLICY_SHA256=" + hashes[0])
    print("PASS: actual Artifact Validation container cases; compatibility of changed existing API remains separate")


if __name__ == "__main__":
    main()
