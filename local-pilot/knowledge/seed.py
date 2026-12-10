"""Import and explicitly activate public synthetic knowledge; no LLM call and no fake approval."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError

ROOT = Path(__file__).resolve().parent
BASE = "http://127.0.0.1:8087"
SERVICE = "calculator"
QUERY = "calculatorpilot"
DOCS = [("CALC-SCOPE", "01-scope.md", "Границы учебного проекта"),
        ("CALC-ENGINEERING", "02-engineering.md", "Инженерные стандарты"),
        ("CALC-QUALITY", "03-quality.md", "Правила испытаний")]


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())


def call(path, credential, body=None, accepted=(200,)):
    """Bounded local API request; never output tokens or raw error bodies."""
    token = os.environ.get("SDD_KNOWLEDGE_" + credential + "_TOKEN")
    if not token:
        raise RuntimeError("Missing local " + credential + " credential")
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = Request(BASE + path, data=data,
                      headers={"Authorization": "Bearer " + token, "Content-Type": "application/json; charset=utf-8"})
    try:
        with OPENER.open(request, timeout=30) as response:
            status = response.status
            raw = response.read(2 * 1024 * 1024 + 1)
    except HTTPError as error:
        status = error.code
        raw = error.read(65536)
    if status not in accepted:
        raise RuntimeError(path + " HTTP " + str(status))
    if len(raw) > 2 * 1024 * 1024:
        raise RuntimeError("Response too large")
    return status, json.loads(raw.decode("utf-8"))


def source_revision():
    """Identify exact committed source, refusing modified document files."""
    root = ROOT.parents[1]
    result = subprocess.run(["git", "status", "--porcelain", "--", "local-pilot/knowledge/documents"],
                            cwd=root, capture_output=True, check=True, text=True)
    if result.stdout.strip():
        raise RuntimeError("Commit or restore knowledge source changes before importing")
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()


def documents():
    revision = source_revision()
    for doc, filename, title in DOCS:
        # Git blob bytes are authoritative; working-tree CRLF conversion must not change the digest.
        path = "local-pilot/knowledge/documents/" + filename
        raw = subprocess.check_output(["git", "show", revision + ":" + path], cwd=ROOT.parents[1])
        content = raw.decode("utf-8")
        sha = hashlib.sha256(raw).hexdigest()
        yield doc, dict(revision="r-" + sha[:24], title=title, source="git:" + path,
                        sourceRevision=revision, service=SERVICE, content=content), sha


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--activate", action="store_true", help="explicit local human activation of the exact reviewed documents")
    args = parser.parse_args()
    material = list(documents())
    for doc, payload, sha in material:
        path = "/v1/documents/" + doc
        status, result = call(path + "/revisions", "WRITE", payload, accepted=(201, 409))
        if status == 409:
            _, versions = call(path + "/revisions", "WRITE")
            if not any(v.get("revision") == payload["revision"] and v.get("sha256") == sha for v in versions):
                raise RuntimeError("Existing revision does not match local content")
        elif result.get("sha256") != sha:
            raise RuntimeError("Imported digest mismatch")
        print(doc, payload["revision"], sha, "IMPORTED" if status == 201 else "ALREADY_IMPORTED")
    if not args.activate:
        print("DRAFTS ONLY. Read the three source documents; no automatic activation.")
        return
    print("Review exact documents and digests above. This is a local single-operator simulation.")
    if input("Type ACTIVATE CALCULATOR to publish: ").strip() != "ACTIVATE CALCULATOR":
        print("NOT ACTIVATED")
        return
    for doc, payload, sha in material:
        path = "/v1/documents/" + doc
        status, active = call(path, "READ", accepted=(200, 404))
        if status == 200 and active.get("revision") == payload["revision"] and active.get("sha256") == sha:
            print(doc, "ALREADY_ACTIVE")
            continue
        if status == 200:
            raise RuntimeError("Different active revision: explicit change procedure required")
        call(path + "/activate", "APPROVE", dict(revision=payload["revision"],
             expectedCurrentRevision=None, approvalRef="LOCAL-PILOT-SIMULATED-HUMAN-" + sha[:16]))
        print(doc, "ACTIVE")
    _, search = call("/v1/knowledge/search", "READ", dict(query=QUERY, service=SERVICE, mode="lexical", limit=8))
    ids = {hit["documentId"] for hit in search["results"]}
    if not {d[0] for d in DOCS}.issubset(ids):
        raise RuntimeError("Expected calculator knowledge not found")
    _, package = call("/v1/context-packages", "READ", dict(storyId="CALC-KNOWLEDGE-SMOKE",
             query=QUERY, service=SERVICE, mode="lexical", limit=8, maxChars=6000), accepted=(201,))
    _, confirmed = call("/v1/context-packages/" + package["id"], "READ")
    if not {d[0] for d in DOCS}.issubset({hit["documentId"] for hit in confirmed["items"]}):
        raise RuntimeError("Incomplete context package")
    call("/v1/context-packages/" + package["id"], "OTHER", accepted=(404,))
    print("Context package:", package["id"], "documents:", ", ".join(sorted(ids)))
    print("PASS: actual Knowledge Service import + explicit activation + lexical retrieval + package + scope isolation")


if __name__ == "__main__":
    main()
