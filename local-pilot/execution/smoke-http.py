"""Synthetic end-to-end HTTP checks from Windows; no worker or model calls."""
import copy
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import uuid
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "platform" / "execution"))
from protocol import canonical, digest, validation_report
import smoke

VALIDATION = os.environ["SDD_ARTIFACT_VALIDATE_TOKEN"]
EXEC = os.environ["SDD_TOOL_EXEC_TOKEN"]
EVIDENCE = os.environ["SDD_TOOL_EVIDENCE_TOKEN"]
POLICY = "650aff32a017da8ef12c38614799bf4e9a97ebe8e2d688c2c9a0bb67966563bd"
JAVA = "sha256:f5ccefb9e1cfdfebd1f0face60c09d68044ecf58404bf3b2a47eaf0316dd579c"
IMAGE = "sha256:80462859107dbe9ca325ebe94107d37931f8e3201e93e0104a8e986993bdebf5"


def require(condition, label):
    if not condition:
        raise RuntimeError(label)


def call(path, token, body, expected=200):
    req = Request(smoke.BASE + path, data=canonical(body),
                  headers={"Content-Type": "application/json", "Authorization": "Bearer " + token})
    try:
        with smoke.OPENER.open(req, timeout=250) as response:
            status, value = response.status, json.load(response)
    except HTTPError as exc:
        status, value = exc.code, json.load(exc)
    require(status == expected, f"{path}: HTTP {status}, expected {expected}")
    return value


def source(path):
    return subprocess.check_output(["git", "cat-file", "blob", "HEAD:" + path], cwd=ROOT).decode("utf-8")


def job(profile, files):
    return dict(requestId=str(uuid.uuid4()), runId=str(uuid.uuid4()), snapshotSha256="a"*64,
                profile=profile, files=files)


def verify(path, token, payload, expected, image, required=None, forbidden=()):
    receipt = call(path, token, payload)
    result = receipt.get("result") or {}
    require(receipt["status"] == expected, f"{payload['profile']}: expected {expected}; got {receipt['status']}; reason={result.get('reason')}")
    require(receipt["receiptId"] == payload["requestId"] and receipt["runId"] == payload["runId"]
            and receipt["snapshotSha256"] == payload["snapshotSha256"] and receipt["profile"] == payload["profile"],
            "Receipt identity mismatch")
    require(receipt["inputSha256"] == digest(payload) and receipt["bundleSha256"] == digest(payload["files"]),
            "Receipt digest mismatch")
    require(result["imageId"] == image and result["inputSha256"] == digest(payload), "Sandbox binding mismatch")
    require(result["status"] == expected and result["exitCode"] == {"PASS": 0, "FAIL": 1}[expected],
            "Unexpected Sandbox exit")
    query = {key: receipt[key] for key in ("receiptId", "runId", "snapshotSha256")}
    require(call("/v1/tools/evidence", EVIDENCE, query) == receipt, "Evidence differs")
    require(call(path, token, payload) == receipt, "Replay changed receipt")
    if payload["profile"] != "artifact-verify":
        require(result["fileSha256"] == {p: hashlib.sha256(t.encode()).hexdigest() for p,t in payload["files"].items()},
                "File hash mismatch")
    else:
        report = validation_report(result["validationReport"], payload)
        require(report["policySha256"] == POLICY and report["status"] == expected, "Validation policy mismatch")
        if expected == "PASS":
            rules = {c["ruleId"] for c in report["checks"] if c["status"] == "PASS"}
            mandatory = {"TRC-SPHINX", "ARCH-MODEL", "CODE-CHECKSTYLE", "CODE-PMD", "DEPLOY-SHELLCHECK"} if required is None else set(required)
            require(mandatory <= rules,
                    "Missing mandatory rule")
        require(not any(c["validator"] in forbidden for c in report["checks"]), "Unrelated specialized validator invoked")
    print(f"PASS: {payload['profile']} {expected}; receipt and image binding")
    return receipt


def main():
    global POLICY, JAVA, IMAGE
    if len(sys.argv)==2:
        pins = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8-sig"))
        require(pins["sourceCommit"] == subprocess.check_output(["git","rev-parse","HEAD"], cwd=ROOT).decode().strip(), "Wrong admission")
        POLICY, JAVA, IMAGE = pins["policySha256"], pins["javaImageId"], pins["validationImageId"]
    require(not sys.flags.optimize, "Do not disable assertions")
    require(os.environ.get("SDD_ORCHESTRATOR_WORKER_ENABLED") == "false", "Worker must remain disabled")
    require(os.environ.get("SDD_VALIDATION_POLICY_SHA256") == POLICY, "Source policy not confirmed")
    smoke.main()
    seed = "local-pilot/sandbox/maven-seed/"
    names = ("pom.xml", "src/main/java/org/sdd/pilot/BrowserApp.java", "src/main/java/org/sdd/pilot/Probe.java", "src/test/java/org/sdd/pilot/ProbeTest.java")
    files = {name: source(seed + name) for name in names}
    verify("/v1/tools/execute", EXEC, job("maven-verify", files), "PASS", JAVA)
    if len(sys.argv)==2:
        web = dict(files)
        for path in ("src/main/resources/static/index.html","src/main/resources/static/style.css",
                     "src/main/resources/static/app.js","src/test/browser/ui.json"):
            web[path] = source("local-pilot/sandbox/browser-seed/" + path)
        verify("/v1/tools/execute", EXEC, job("maven-verify", web), "PASS", JAVA)
        web["src/test/browser/ui.json"] = web["src/test/browser/ui.json"].replace('"7"', '"8"')
        verify("/v1/tools/execute", EXEC, job("maven-verify", web), "FAIL", JAVA)
    broken = dict(files)
    broken[names[-1]] = broken[names[-1]].replace("assertEquals(7,", "assertEquals(8,")
    require(broken != files, "Negative Maven fixture unchanged")
    verify("/v1/tools/execute", EXEC, job("maven-verify", broken), "FAIL", JAVA)
    fixture = "examples/US-DEMO-001/typed/"
    full = job("artifact-verify", {"bundle.json": source(fixture + "bundle.json")})
    call("/v1/tools/validate", EXEC, full, 401)
    call("/v1/tools/validate", EVIDENCE, full, 401)
    call("/v1/tools/execute", EXEC, full, 403)
    call("/v1/tools/validate", VALIDATION, job("java-verify", {"PilotTest.java": "class PilotTest {}"}), 403)
    verify("/v1/tools/validate", VALIDATION, full, "PASS", IMAGE)
    invalid = job("artifact-verify", {"bundle.json": source(fixture + "invalid-dangling.json")})
    receipt = verify("/v1/tools/validate", VALIDATION, invalid, "FAIL", IMAGE)
    require(any(c["validator"] == "sdd" and c["status"] == "FAIL" for c in receipt["result"]["validationReport"]["checks"]),
            "Negative traceability finding absent")
    print("PASS: execution HTTP and validation receipt smoke; not a full security assessment")


if __name__ == "__main__":
    main()
