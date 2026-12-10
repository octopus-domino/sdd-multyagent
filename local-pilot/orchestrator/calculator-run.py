"""Single synthetic calculator pilot: stage/read only; never approve or retry a run.

The Java worker is started separately. A failed or uncertain POST is never retried
automatically. The original Kaneo story is not changed.
"""
import argparse
import importlib.util
import json
import os
import re
from pathlib import Path
from urllib.request import Request
from urllib.error import HTTPError

spec = importlib.util.spec_from_file_location("check_calculator", Path(__file__).with_name("check-calculator.py"))
checks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checks)

BASE = checks.O
ADMIN = "SDD_ORCHESTRATOR_OPERATE_TOKEN"
SUBMIT = "SDD_ORCHESTRATOR_SUBMIT_TOKEN"
STORY_ID = "CALC-PILOT-001"
STORY = (
    "Синтетический пилот на основе задачи Kaneo «Базовый веб-калькулятор». "
    "Пользователь выполняет сложение, вычитание, умножение и деление целых и дробных чисел; "
    "ошибки обрабатываются корректно. Первый этап согласно CALC-SCOPE: Java 21, Maven, "
    "документированный HTTP API, автоматизированные тесты, инструкция локального развёртывания "
    "и проект веб-интерфейса. Реализация HTML/CSS/JavaScript и полная исходная история "
    "не входят в допущенные форматы этого прохода и не считаются выполненными. "
    "Уточнить допустимые диапазоны, отрицательные значения, точность, округление и ошибки "
    "в проектных артефактах до реализации. API First. Только синтетика, без внешнего "
    "согласования, промышленной поставки и реальных данных."
)
PAYLOAD = {"storyId": STORY_ID, "service": "calculator", "story": STORY,
           "query": "calculatorpilot", "externalApprovalRequired": False}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def call(path, credential=ADMIN, body=None, expected=200):
    token = os.environ.get(credential, "")
    require(re.fullmatch(r"[!-~]{32,1024}", token) is not None, "Missing local token: " + credential)
    request = Request(BASE + path, data=None if body is None else json.dumps(
        body, ensure_ascii=False).encode("utf-8"),
        headers={"Authorization": "Bearer " + token, "Content-Type": "application/json; charset=utf-8"})
    try:
        with checks.OPENER.open(request, timeout=30) as response:
            status = response.status
            raw = response.read(2 * 1024 * 1024 + 1)
    except HTTPError as error:
        status = error.code
        raw = error.read(65536)
    require(status == expected, f"{path}: HTTP {status}, expected {expected}")
    require(len(raw) <= 2 * 1024 * 1024, "Response too large")
    return json.loads(raw)


def identity(enabled):
    me = call("/v1/workspace/me")
    require(me["id"] == "operator" and me["scope"] == "demo"
            and me["workerEnabled"] is enabled, "Unexpected operator or worker state")
    require({r["role"]: r["contractSha256"] for r in me["roles"]} == checks.role_hashes(),
            "Runtime passport digest mismatch")
    active = call("/v1/approvals/config")["active"]
    require(active and active["id"] == checks.POLICY_ID and active["sha256"] == checks.POLICY_SHA,
            "Frozen matrix mismatch")


def page():
    p = call("/v1/workspace/runs?status=ALL&offset=0")
    require(not p["hasNext"] and sum(p["counts"].values()) == len(p["rows"]), "Unexpected workspace size")
    return p["rows"]


def only_run():
    rows = page()
    require(len(rows) == 1 and rows[0]["storyId"] == STORY_ID and rows[0]["service"] == "calculator",
            "Expected exactly one staged calculator story")
    return rows[0]["id"]


def verify_staged():
    identity(False)
    run_id = only_run()
    details = call("/v1/workspace/runs/" + run_id)
    state = details["summary"]
    require(details["creator"] == "submitter" and details["service"] == "calculator"
            and details["story"] == STORY and details["externalApprovalRequired"] is False
            and state["status"] == "READY" and state["step"] == 0 and state["version"] == 0
            and state["attempts"] == 0 and state["contextPackageId"] is None
            and not details["history"] and not details["decisions"],
            "Staged story differs or was already executed; no restart or retry")
    return run_id


def stage():
    identity(False)
    rows = page()
    if rows:
        run_id = verify_staged()
        print("REUSE: staged run", run_id)
        return
    submit = call("/v1/workspace/me", SUBMIT)
    require(submit["id"] == "submitter" and submit["scope"] == "demo"
            and "create" in submit["permissions"] and submit["workerEnabled"] is False,
            "Unexpected submitter")
    result = call("/v1/runs", SUBMIT, PAYLOAD, 201)
    run_id = verify_staged()
    require(result["id"] == run_id, "Staged run identity mismatch")
    print("PASS: staged exactly one synthetic story", run_id)
    print("Worker disabled; no model invocation, approval, or tracker mutation.")


def status():
    me = call("/v1/workspace/me")
    require(me["id"] == "operator" and me["scope"] == "demo", "Unexpected identity")
    run_id = only_run()
    state = call("/v1/runs/" + run_id)
    require(state["storyId"] == STORY_ID, "Unexpected story")
    step = next((s["id"] for i, s in enumerate(me["steps"]) if i == state["step"]), "?")
    print("RUN:", run_id, "story", STORY_ID, "worker", me["workerEnabled"])
    print("STATE:", state["status"], "stage", state["stage"], "step", step,
          "attempts", state["attempts"], "version", state["version"])
    print("SNAPSHOT:", state["snapshotSha256"])
    print("WORKFLOW:", state["workflowSha256"])
    print("FAILURE:", state["failure"] or "-")
    for d in state["history"]:
        print("HISTORY:", d["stepId"], d["role"], "attempt", d["attempt"], d["sha256"])
    if state["status"] in ("WAITING_HUMAN", "BLOCKED", "COMPLETE"):
        details = call("/v1/workspace/runs/" + run_id)
        for draft in details["history"]:
            validation = draft.get("validation")
            if validation:
                print("VALIDATION:", draft["stepId"], validation["status"], validation.get("receiptId"))
                for item in validation["checks"]:
                    if item["status"] in ("FAIL", "ERROR", "NOT_RUN"):
                        # ASCII-safe for Windows PowerShell, without printing draft content.
                        print("CHECK:", item["ruleId"], item["validator"], item["status"],
                              json.dumps(item["message"], ensure_ascii=True))
        if state["status"] == "WAITING_HUMAN":
            view = call("/v1/approvals/runs/" + run_id)
            print("APPROVALS synchronized:", view["synchronized"])
            stored = view.get("stored")
            if stored:
                approval = stored["state"]
                ids = set(approval["activeKeys"].values())
                for round_ in approval["rounds"]:
                    if round_["id"] in ids:
                        print("ROUND:", round_["revision"]["unit"]["type"], round_["status"])
                        for slot in round_["slots"]:
                            if slot["status"] == "PENDING":
                                print("PENDING:", slot["role"], slot["assignee"], slot["taskId"])
    print("Read-only observation; no approvals or retries performed.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("stage", "verify-staged", "status"))
    args = parser.parse_args()
    if args.action == "stage":
        stage()
    elif args.action == "verify-staged":
        print("PASS: staged run", verify_staged())
    else:
        status()
