"""Verify the frozen matrix, calculator knowledge and deployed role bytes; no model calls."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
O = "http://127.0.0.1:8086"
K = "http://127.0.0.1:8087"
ROLES = {"analyst", "architect", "developer", "devops", "lead", "operations", "qa", "sdet"}
POLICY_ID = "986227fe-dd3d-4bd3-a582-24993e98b270"
POLICY_SHA = "2cf7180251126c887f6c3782c71d27e4594f7d2b7f8810b9e575a21bc107d6da"
DOCS = {"CALC-SCOPE": "01-scope.md", "CALC-ENGINEERING": "02-engineering.md",
        "CALC-QUALITY": "03-quality.md"}
JAR = ROOT / "platform/orchestrator/target/orchestrator-0.1.0-SNAPSHOT.jar"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def request(base, path, token, body=None):
    value = os.environ.get(token, "")
    require(re.fullmatch(r"[!-~]{32,1024}", value) is not None, "Missing local token: " + token)
    req = Request(base + path, data=None if body is None else json.dumps(body).encode("utf-8"),
                  headers={"Authorization": "Bearer " + value, "Content-Type": "application/json"})
    with OPENER.open(req, timeout=30) as response:
        require(response.status == 200, "Unexpected HTTP status")
        raw = response.read(2 * 1024 * 1024 + 1)
    require(len(raw) <= 2 * 1024 * 1024, "Oversized response")
    return json.loads(raw)


def committed(path):
    return subprocess.check_output(["git", "show", "HEAD:" + path], cwd=ROOT, timeout=20)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def role_hashes():
    result = {}
    with ZipFile(JAR) as jar:
        require("BOOT-INF/classes/static/index.html" in jar.namelist(),
                "Existing Workspace dist is missing in the rebuilt JAR")
        for role in sorted(ROLES):
            path = "platform/orchestrator/src/main/resources/roles/" + role + ".md"
            source = committed(path)
            raw = jar.read("BOOT-INF/classes/roles/" + role + ".md")
            require(source.replace(b"\r\n", b"\n") == raw.replace(b"\r\n", b"\n"),
                    "JAR role differs from committed source: " + role)
            require(b"Version: 0.2" in raw or "Версия: 0.2" in raw.decode("utf-8"),
                    "Missing pilot passport revision: " + role)
            require(0 < len(raw) <= 16000, "Role resource exceeds runtime read limit")
            result[role] = sha(raw)
        source = committed("platform/orchestrator/src/main/resources/roles/team.md")
        raw = jar.read("BOOT-INF/classes/roles/team.md")
        require(source.replace(b"\r\n", b"\n") == raw.replace(b"\r\n", b"\n"),
                "Shared team contract differs from committed source")
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--before-upgrade", action="store_true",
                        help="Check the old running orchestrator and require an empty workspace")
    parser.add_argument("--jar-only", action="store_true", help="Verify rebuilt JAR before starting")
    parser.add_argument("--allow-staged", action="store_true",
                        help="Also allow exactly one untouched staged Calculator pilot run")
    args = parser.parse_args()
    require(sum((args.before_upgrade, args.jar_only, args.allow_staged)) <= 1, "Conflicting modes")
    if args.jar_only:
        for role, digest in role_hashes().items():
            print("JAR ROLE:", role, digest)
        print("PASS: eight committed role resources and bundled Workspace")
        return
    admin = "SDD_ORCHESTRATOR_OPERATE_TOKEN"
    require(os.environ.get("SDD_ORCHESTRATOR_WORKER_ENABLED") == "false", "Worker must remain disabled")
    me = request(O, "/v1/workspace/me", admin)
    require(me["id"] == "operator" and me["scope"] == "demo" and me["workerEnabled"] is False,
            "Unexpected operator or worker state")
    roles = me["roles"]
    require(len(roles) == 8 and {r["role"] for r in roles} == ROLES
            and all(r["profile"] == "reasoning" for r in roles), "Unexpected digital roles")
    page = request(O, "/v1/workspace/runs?status=ALL&offset=0", admin)
    empty = not page["rows"] and not page["hasNext"] and not any(page["counts"].values())
    staged = (args.allow_staged and not page["hasNext"] and len(page["rows"]) == 1
              and sum(page["counts"].values()) == 1
              and page["rows"][0]["storyId"] == "CALC-PILOT-001"
              and page["rows"][0]["service"] == "calculator"
              and page["rows"][0]["status"] == "READY"
              and page["rows"][0]["version"] == 0 and page["rows"][0]["attempts"] == 0)
    require(empty or staged,
            "Existing stories require explicit compatibility review; no automatic role upgrade")
    active = request(O, "/v1/approvals/config", admin)["active"]
    require(active is not None and active["id"] == POLICY_ID and active["version"] == 1
            and active["sha256"] == POLICY_SHA, "Previously accepted approval policy differs")
    token = "SDD_KNOWLEDGE_READ_TOKEN"
    for doc, filename in DOCS.items():
        path = "local-pilot/knowledge/documents/" + filename
        digest = sha(committed(path))
        data = request(K, "/v1/documents/" + doc, token)
        require(data["documentId"] == doc and data["service"] == "calculator"
                and data["source"] == "git:" + path and data["sha256"] == digest
                and sha(data["content"].encode("utf-8")) == digest and bool(data["approvalRef"]),
                "Active knowledge differs: " + doc)
        print("KNOWLEDGE:", doc, data["revision"], digest)
    search = request(K, "/v1/knowledge/search", token,
                     {"query": "calculatorpilot", "service": "calculator", "mode": "lexical", "limit": 8})
    require(search["mode"] == "lexical"
            and set(DOCS).issubset({hit["documentId"] for hit in search["results"]}),
            "Calculator knowledge search incomplete")
    print("PASS: three active calculator knowledge revisions, lexical retrieval, unchanged matrix, " + ("empty workspace" if empty else "one untouched staged run"))
    if not args.before_upgrade:
        expected = role_hashes()
        actual = {r["role"]: r["contractSha256"] for r in roles}
        require(expected == actual, "Running role digests differ from rebuilt JAR")
        for role, digest in sorted(actual.items()):
            print("ROLE 0.2:", role, digest)
        print("PASS: eight updated runtime passports verified; worker remains disabled")
    else:
        print("PASS: pre-upgrade checks; no changes made")


if __name__ == "__main__":
    main()
