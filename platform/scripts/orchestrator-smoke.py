#!/usr/bin/env python3
"""Сквозная проверка трёх сервисов на одноразовых БД и синтетическом исполнителе."""
import json
import os
import time
import uuid
from approval_fixture import ensure_policy, complete_approvals
from pathlib import Path
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError


class NoRedirect(HTTPRedirectHandler):
    """Не переходит по адресам, возвращённым сервером."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        """Запрещает повтор по перенаправлению."""
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())
K = "http://127.0.0.1:8087"
O = "http://127.0.0.1:8086"
COUNT = 0


def call(base, path, token_name, body=None, expected=200):
    """Выполняет локальный запрос без вывода секретов и материалов."""
    global COUNT
    headers = {"Authorization": "Bearer " + os.environ[token_name], "Content-Type": "application/json"}
    req = Request(base + path, headers=headers, data=None if body is None else json.dumps(body).encode())
    try:
        with OPENER.open(req, timeout=180) as response:
            status, data = response.status, json.load(response)
    except HTTPError as error:
        status, data = error.code, json.load(error)
    assert status == expected, (path, status, expected)
    COUNT += 1
    return data


def wait_gate(path, stage, exercise=False):
    """Ждёт конкретную контрольную точку с ограничением времени; не проходит её."""
    deadline = time.monotonic() + 1800
    while time.monotonic() < deadline:
        state = call(O, path, "SDD_ORCHESTRATOR_SUBMIT_TOKEN")
        assert state["status"] not in ("BLOCKED", "COMPLETE"), state["status"]
        if state["status"] == "WAITING_HUMAN":
            assert state["stage"] == stage
            if state.get("approvalPhase") == "GATE":
                return state
            assert state.get("approvalPhase") in ("STORY","ARTIFACT")
            complete_approvals(call,O,state["id"],exercise=exercise and state["step"]==0 and state["approvalPhase"]=="ARTIFACT")
        time.sleep(1)
    raise AssertionError("gate timeout")


def decision(path, token, state, action, **kwargs):
    """Передаёт решение только по точной редакции учебного набора."""
    return call(O, path + "/decision", token, dict(expectedVersion=state["version"],
        snapshotSha256=state["snapshotSha256"], decision=action, evidenceRef=kwargs.pop("evidenceRef", "SYNTHETIC-ONLY"), **kwargs))


def main():
    """Проверяет передачу результатов, три независимых согласования, доработку и отзыв знаний."""
    ensure_policy(call, O)
    suffix = uuid.uuid4().hex
    marker = "marker" + suffix
    doc = "/v1/documents/DEMO-" + suffix
    call(K, doc + "/revisions", "SDD_KNOWLEDGE_WRITE_TOKEN", dict(revision="1", title="Учебное правило",
        source="git:demo/policy.md", sourceRevision="fixture", service="certificate-validation",
        content="# Учебное правило\n" + marker + " Не подтверждать действительность без сведений."), 201)
    call(K, doc + "/activate", "SDD_KNOWLEDGE_APPROVE_TOKEN",
         dict(revision="1", expectedCurrentRevision=None, approvalRef="SYNTHETIC-ONLY"))
    roles = call(O, "/v1/agents", "SDD_ORCHESTRATOR_SUBMIT_TOKEN")
    assert len(roles) == 8
    start = call(O, "/v1/runs", "SDD_ORCHESTRATOR_SUBMIT_TOKEN", dict(storyId="US-" + suffix,
        service="certificate-validation", story="Учебный сценарий: различить отсутствие сведений и доказанный отзыв.",
        query=marker, externalApprovalRequired=True), 201)
    path = "/v1/runs/" + start["id"]
    assert start["approvalPhase"]=="STORY" and start["attempts"]==0
    gate = wait_gate(path, "DESIGN",exercise=True)
    assert len(gate["history"]) == 7
    body = dict(expectedVersion=gate["version"], snapshotSha256=gate["snapshotSha256"],
                decision="APPROVE", evidenceRef="SYNTHETIC-ONLY", externalRef="SYNTHETIC-ONLY")
    call(O, path + "/decision", "SDD_ORCHESTRATOR_SUBMIT_TOKEN", body, 403)
    call(O, path + "/decision", "SDD_ORCHESTRATOR_DESIGN_TOKEN",
         dict(body, snapshotSha256="0" * 64), 409)
    # At G-DESIGN individual approvals have already completed; missing external evidence still blocks.
    missing = dict(body)
    del missing["externalRef"]
    call(O, path + "/decision", "SDD_ORCHESTRATOR_DESIGN_TOKEN", missing, 409)
    decision(path, "SDD_ORCHESTRATOR_DESIGN_TOKEN", gate, "REWORK", feedback="Учебная доработка")
    gate2 = wait_gate(path, "DESIGN")
    assert len(gate2["history"]) == 14 and gate2["snapshotSha256"] != gate["snapshotSha256"]
    decision(path, "SDD_ORCHESTRATOR_DESIGN_TOKEN", gate2, "APPROVE", externalRef="SYNTHETIC-ONLY")
    quality = wait_gate(path, "IMPLEMENT")
    complete_approvals(call,O,start["id"])
    # Выполняем именно проверенные Java-исходники и тесты.
    drafts = call(O, path + "/drafts", "SDD_ORCHESTRATOR_SUBMIT_TOKEN")
    submitted = {p: text for d in drafts if d["stepId"] in ("code", "automated-tests")
                 for p, text in json.loads(d["content"])["files"].items()}
    assert submitted and all(d["validation"]["status"] == "PASS" for d in drafts)
    submitted["pom.xml"] = (Path(__file__).resolve().parents[2] /
                            "examples/US-DEMO-001/typed/pom.xml").read_text(encoding="utf-8")
    receipt = call("http://127.0.0.1:8089", "/v1/tools/execute", "SDD_TOOL_EXEC_TOKEN",
                   dict(requestId=str(uuid.uuid4()), runId=start["id"], snapshotSha256=quality["snapshotSha256"],
                        profile="maven-verify", files=submitted))
    assert receipt["status"] == "PASS"
    quality = decision(path, "SDD_ORCHESTRATOR_QUALITY_TOKEN", quality, "QA_PASS", evidenceRef=receipt["receiptId"])
    decision(path, "SDD_ORCHESTRATOR_LEAD_TOKEN", quality, "APPROVE", evidenceRef=receipt["receiptId"])
    release = wait_gate(path, "RELEASE")
    complete_approvals(call,O,start["id"])
    final = decision(path, "SDD_ORCHESTRATOR_RELEASE_TOKEN", release, "APPROVE")
    assert final["status"] == "COMPLETE" and len(final["history"]) == 23
    drafts = call(O, path + "/drafts", "SDD_ORCHESTRATOR_SUBMIT_TOKEN")
    assert len(drafts) == 16 and len({d["role"] for d in drafts}) == 8
    assert all(d["validation"]["status"] == "PASS" and json.loads(d["content"])["stepId"] == d["stepId"] for d in drafts)
    call(K, doc + "/revoke", "SDD_KNOWLEDGE_APPROVE_TOKEN",
         dict(expectedCurrentRevision="1", reasonRef="SYNTHETIC-ONLY"))
    try:
        call(O, path + "/drafts", "SDD_ORCHESTRATOR_SUBMIT_TOKEN", expected=502)
    except AssertionError:
        # Несовпадение статуса считается дефектом, не успешным отказом.
        raise
    print(f"PASS: {COUNT} HTTP-проверок; только синтетический стенд")


if __name__ == "__main__":
    main()
