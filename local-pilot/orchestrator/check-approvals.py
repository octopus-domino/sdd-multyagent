"""Read-only preflight and explicitly requested first synthetic approval publication.

Never runs agents, creates a story, decides a task, or replaces an active policy.
Run only against the existing local demo instance. Tokens remain in the process environment.
"""
import argparse
import copy
import json
import os
import re
import sys
import uuid
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "platform" / "scripts"))
from approval_fixture import ADMIN, SUBMIT, ASSIGNEES, TOKENS

BASE = "http://127.0.0.1:8086"
ROLES = {"analyst", "architect", "lead", "developer", "qa", "sdet", "devops", "operations"}
TYPES = {"STORY", "REQUIREMENTS", "ARCHITECTURE", "ARCHITECTURE_MODEL", "API",
         "TEST_PLAN", "CONTRACT_TESTS", "IMPLEMENTATION_PLAN", "CODE", "AUTOTESTS",
         "QUALITY_REVIEW", "DEVELOPER_REVIEW", "ARCHITECTURE_REVIEW", "PR_REVIEW",
         "DEPLOYMENT", "RUNBOOK", "RELEASE_REVIEW"}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def call(path, token_name, body=None, expected=200):
    headers = {"Accept": "application/json"}
    if token_name:
        headers["Authorization"] = "Bearer " + os.environ[token_name]
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")
    request = Request(BASE + path, headers=headers, data=data)
    try:
        with OPENER.open(request, timeout=180) as response:
            status = response.status
            result = response.read(4 * 1024 * 1024 + 1)
    except HTTPError as error:
        status = error.code
        result = error.read(4 * 1024 * 1024 + 1)
    require(status == expected, f"{path}: HTTP {status}, expected {expected}")
    require(len(result) <= 4 * 1024 * 1024, "Response too large")
    return json.loads(result)


def xml_check(definition):
    ns = {"d": "http://www.omg.org/spec/DMN/20151101",
          "b": "http://www.omg.org/spec/BPMN/20100524/MODEL"}
    for key in ("dmn", "parallelBpmn", "sequentialBpmn"):
        xml = definition[key]
        require("<!DOCTYPE" not in xml.upper() and "<!ENTITY" not in xml.upper(),
                "Unexpected XML declaration")
        root = ElementTree.fromstring(xml)
        if key == "dmn":
            rules = root.findall(".//d:decisionTable/d:rule", ns)
            require(len(rules) == 136, "DMN rule count mismatch")
            combos = {tuple(x.find("d:text", ns).text for x in rule.findall("d:inputEntry", ns))
                      for rule in rules}
            require(len(combos) == 136 and
                    {x[0].strip('"') for x in combos} == TYPES,
                    "DMN inputs are incomplete")
        else:
            require(len(root.findall(".//b:userTask", ns)) == 2, "BPMN user tasks mismatch")
            loop = root.find(".//b:multiInstanceLoopCharacteristics", ns)
            require(loop is not None and loop.attrib.get("isSequential") ==
                    ("true" if key == "sequentialBpmn" else "false"),
                    "BPMN reviewer mode mismatch")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--publish-first", action="store_true",
                        help="Publish only the first default policy of an empty demo workspace")
    args = parser.parse_args()
    require(os.environ.get("SDD_ORCHESTRATOR_WORKER_ENABLED") == "false",
            "Worker must remain disabled in the current environment")
    names = {ADMIN, SUBMIT, *TOKENS.values()}
    tokens = [os.environ.get(name, "") for name in names]
    require(all(re.fullmatch(r"[!-~]{32,1024}", token) for token in tokens)
            and len(set(tokens)) == len(tokens), "Missing or non-distinct pilot identities")
    identities = {"operator": ADMIN, "submitter": SUBMIT, **TOKENS}
    for identity, token in identities.items():
        me = call("/v1/workspace/me", token)
        require(me["id"] == identity and me["scope"] == "demo"
                and me["workerEnabled"] is False, f"{identity}: identity/scope/worker mismatch")
        if identity == "operator":
            require("approval:admin" in me["permissions"], "Operator missing policy administration")
            require({r["role"] for r in me["roles"]} == ROLES and len(me["roles"]) == 8,
                    "Eight digital roles required")
            for role in sorted(me["roles"], key=lambda r: r["role"]):
                require(role["profile"] == "reasoning"
                        and re.fullmatch(r"[a-f0-9]{64}", role["contractSha256"]),
                        "Role profile or fingerprint mismatch")
                print("ROLE:", role["role"], role["profile"], role["contractSha256"])
        else:
            require("approval:admin" not in me["permissions"], f"{identity}: excessive privileges")
        for role, assignee in ASSIGNEES.items():
            if assignee == identity:
                require("approve:" + role in me["permissions"], f"{identity}: missing approval permission")
        call("/v1/approvals/inbox", token)
    call("/v1/workspace/me", None, expected=401)
    print(f"PASS: {len(identities)} distinct demo identities, eight agent contracts, worker disabled")
    config = call("/v1/approvals/config", ADMIN)
    require(set(config["defaults"]) == TYPES, "Expected 17 default artifact types")
    require(set(config["roles"]) == set(ASSIGNEES), "Approval roles mismatch")
    for role, assignee in ASSIGNEES.items():
        require(role in config["directory"].get(assignee, []), f"Invalid assignment: {role}")
    print("PASS: 17 artifact types, 11 assigned human roles")
    proposal = {"rules": config["defaults"], "assignees": ASSIGNEES}
    active = config["active"]
    if active is not None:
        print("ACTIVE:", active["id"], "version", active["version"], "sha256", active["sha256"])
        require(active["config"] == proposal, "Active policy differs from proposed defaults; no replacement")
    elif not args.publish_first:
        print("NO ACTIVE POLICY: use --publish-first after reviewing the defaults")
        print("PASS: read-only approval preflight; nothing published")
        return
    else:
        page = call("/v1/workspace/runs?status=ALL&offset=0", ADMIN)
        require(not page["rows"] and not page["hasNext"] and
                not any(page["counts"].values()), "Workspace not empty; publication requires separate review")
        request = {"expectedActive": None, "config": proposal}
        call("/v1/approvals/policies", SUBMIT, request, 403)
        invalid = copy.deepcopy(request)
        invalid["config"]["rules"]["CODE"]["reviewers"] = ["peer"]
        call("/v1/approvals/policies", ADMIN, invalid, 400)
        require(call("/v1/approvals/config", ADMIN)["active"] is None,
                "Negative checks unexpectedly changed active policy")
        print("PASS: unauthorized publication and removal of mandatory QA rejected")
        active = call("/v1/approvals/policies", ADMIN, request, 201)
        print("PUBLISHED:", active["id"], "version", active["version"], "sha256", active["sha256"])
    policy_id = str(uuid.UUID(active["id"]))
    require(re.fullmatch(r"[a-f0-9]{64}", active["sha256"]), "Invalid policy fingerprint")
    require(active["config"] == proposal, "Stored policy differs from expected defaults")
    definition = call("/v1/approvals/policies/" + policy_id, ADMIN)
    require(definition["policy"] == active, "Published definition metadata mismatch")
    xml_check(definition)
    require(call("/v1/approvals/config", ADMIN)["active"] == active, "Active policy changed during check")
    print("PASS: active immutable policy readback, 136 DMN rows, both BPMN definitions")
    print("No story creation, model invocation or human decision. Task execution acceptance is still pending.")


if __name__ == "__main__":
    main()
