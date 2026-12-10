"""Сквозной сценарий Team Workspace: только синтетический стенд, без промышленной работы."""
import json
import os
import time
import uuid
from approval_fixture import ensure_policy, complete_approvals
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError

K = "http://127.0.0.1:8087"
O = "http://127.0.0.1:8086"
USER = "SDD_ORCHESTRATOR_SUBMIT_TOKEN"
QA = "SDD_ORCHESTRATOR_QUALITY_TOKEN"


class NoRedirect(HTTPRedirectHandler):
    """Не переходит по адресам, возвращённым сервером."""
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())


def call(base, path, token, body=None, expected=200, events=False):
    """Вызывает только фиксированный локальный адрес; не выводит токен."""
    headers = {"Authorization": "Bearer " + os.environ[token], "Content-Type": "application/json",
               "Accept": "text/event-stream, application/json" if events else "application/json"}
    req = Request(base + path, headers=headers, data=None if body is None else json.dumps(body).encode())
    try:
        with OPENER.open(req, timeout=180) as response:
            status = response.status
            result = response.read().decode("utf-8")
    except HTTPError as error:
        status = error.code
        result = error.read().decode("utf-8")
    assert status == expected, (path, status, expected)
    return result if events and status == 200 else json.loads(result)


def main():
    """Проверяет настоящие данные, ограничения доступа, замечание и события консультации."""
    ensure_policy(call,O)
    suffix = uuid.uuid4().hex
    marker = "workspace" + suffix
    path = "/v1/documents/WS-" + suffix
    me = call(O, "/v1/workspace/me", USER)
    assert me["id"] == "submitter" and len(me["roles"]) == 8
    assert "consult:analyst" in me["permissions"] and "gate:IMPLEMENT" not in me["permissions"]
    call(K, path + "/revisions", "SDD_KNOWLEDGE_WRITE_TOKEN", dict(revision="1", title="Учебный материал",
         source="git:demo/workspace.md", sourceRevision="fixture", service="certificate-validation",
         content="# Учебная политика\n" + marker + " Не подтверждать действительность без сведений."), 201)
    call(K, path + "/activate", "SDD_KNOWLEDGE_APPROVE_TOKEN",
         dict(revision="1", expectedCurrentRevision=None, approvalRef="SYNTHETIC-ONLY"))
    start = call(O, "/v1/runs", USER, dict(storyId="WS-" + suffix, service="certificate-validation",
        story="Учебный сценарий рабочего пространства.", query=marker, externalApprovalRequired=True), 201)
    run_path = "/v1/runs/" + start["id"]
    view_path = "/v1/workspace/runs/" + start["id"]
    deadline = time.monotonic() + 1800
    while time.monotonic() < deadline:
        run = call(O, run_path, USER)
        if run["status"] == "WAITING_HUMAN":
            if run.get("approvalPhase")=="ARTIFACT" and run["step"]==0:
                break
            assert run.get("approvalPhase")=="STORY"
            complete_approvals(call,O,start["id"])
        assert run["status"] not in ("BLOCKED", "COMPLETE"), run["status"]
        time.sleep(1)
    else:
        raise AssertionError("Gate timeout")
    assert run["stage"] == "DESIGN"
    page = call(O, "/v1/workspace/runs?status=WAITING_HUMAN&offset=0", USER)
    assert any(row["id"] == start["id"] for row in page["rows"])
    details = call(O, view_path, USER)
    assert details["summary"]["version"] == run["version"] and len(details["drafts"]) == 1
    draft = details["drafts"][0]
    note = dict(expectedVersion=run["version"], stepId=draft["stepId"], attempt=draft["attempt"],
                sha256=draft["sha256"], line=1, body="Учебное замечание.")
    call(O, view_path + "/notes", QA, dict(note, expectedVersion=run["version"]-1), 409)
    call(O, view_path + "/notes", QA, dict(note, sha256="0"*64), 409)
    result = call(O, view_path + "/notes", QA, note, 201)
    assert result["author"] == "quality-approver"
    assert any(n["id"] == result["id"] for n in call(O, view_path, USER)["notes"])
    # Manual edit must be rejected for QA and accepted for the assigned human analyst.
    original=json.loads(draft["content"])
    original["nodes"][0]["statement"]+=" Уточнено человеком."
    edit=dict(expectedVersion=run["version"],snapshotSha256=run["snapshotSha256"],attempt=draft["attempt"],
        sha256=draft["sha256"],title=original["title"],summary=original["summary"],nodes=original["nodes"],reason="Synthetic human edit")
    endpoint=view_path+"/requirements/edit"
    call(O,endpoint,QA,edit,403)
    saved=call(O,endpoint,"SDD_APPROVAL_ANALYST_TOKEN",edit)
    assert saved["saved"] and saved["summary"]["approvalPhase"]=="ARTIFACT"
    edited=call(O,view_path,USER)
    assert edited["drafts"][0]["editedBy"]=="analyst-reviewer" and len(edited["history"])==2
    assert edited["summary"]["step"]==0 and edited["summary"]["status"]=="WAITING_HUMAN"
    assert edited["drafts"][0]["sha256"]!=draft["sha256"]
    call(O,endpoint,"SDD_APPROVAL_ANALYST_TOKEN",edit,409)
    chat = dict(threadId=str(uuid.uuid4()), runId=str(uuid.uuid4()), state={"contextPackageId": None},
        messages=[{"id": "m1", "role": "user", "content": marker}], tools=[], context=[],
        forwardedProps={"role": "analyst", "service": "certificate-validation"})
    call(O, "/v1/workspace/consult", QA, chat, 403, events=True)
    stream = call(O, "/v1/workspace/consult", USER, chat, events=True)
    events = [json.loads(part[6:]) for part in stream.strip().split("\n\n")]
    assert [event["type"] for event in events] == ["RUN_STARTED","TEXT_MESSAGE_START","TEXT_MESSAGE_CONTENT",
        "TEXT_MESSAGE_END","STATE_SNAPSHOT","RUN_FINISHED"]
    assert events[2]["delta"] == "fixture-only"
    package = events[4]["snapshot"]["contextPackageId"]
    call(K, path + "/revoke", "SDD_KNOWLEDGE_APPROVE_TOKEN",
         dict(expectedCurrentRevision="1", reasonRef="SYNTHETIC-ONLY"))
    call(O, view_path, USER, expected=502)
    chat["state"]["contextPackageId"] = package
    chat["runId"] = str(uuid.uuid4())
    call(O, "/v1/workspace/consult", USER, chat, 502, events=True)
    print("PASS: synthetic workspace API scenario; no real model or browser validation")


if __name__ == "__main__":
    main()
