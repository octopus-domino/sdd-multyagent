"""Admission and read-only observation of one new v3 synthetic calculator run.

Never approves a task, retries an agent, modifies the old run, or writes Kaneo.
Run using the existing local PowerShell token session.
"""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
from zipfile import ZipFile

HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location("legacy_calc",HERE/"calculator-run.py")
calc=importlib.util.module_from_spec(spec);spec.loader.exec_module(calc)
checks=calc.checks
require=calc.require
OLD="a35a57f4-838f-4e94-af07-71795199dc51"
OLD_WORKFLOW="aa2db01108dc35cbf5a0045ce6ea8d309dcd43525986d6e403e6dc561c5b3c11"
STORY_ID="CALC-PILOT-002"
PAYLOAD={**calc.PAYLOAD,"storyId":STORY_ID}
POLICY="650aff32a017da8ef12c38614799bf4e9a97ebe8e2d688c2c9a0bb67966563bd"

def role_hashes():
    result={}
    with ZipFile(checks.JAR) as jar:
        require("BOOT-INF/classes/static/assets/index-PQokqAlu.js" in jar.namelist(),"Accepted v3 frontend missing")
        require("BOOT-INF/classes/org/sdd/orchestrator/RequirementsEditor.class" in jar.namelist(),"Requirements editor missing")
        for role in sorted(checks.ROLES|{"team"}):
            source=checks.committed("platform/orchestrator/src/main/resources/roles/"+role+".md")
            raw=jar.read("BOOT-INF/classes/roles/"+role+".md")
            require(source.replace(b"\r\n",b"\n")==raw.replace(b"\r\n",b"\n"),"Role resource mismatch: "+role)
            if role!="team": result[role]=checks.sha(raw.replace(b"\r\n",b"\n"))
    return result

def preflight(enabled):
    require(os.environ.get("SDD_VALIDATION_POLICY_SHA256")==POLICY,"Unexpected accepted validator policy")
    me=calc.call("/v1/workspace/me")
    require(me["id"]=="operator" and me["scope"]=="demo" and me["workerEnabled"] is enabled,"Unexpected operator/worker")
    require([s["id"] for s in me["steps"]]==[
        "requirements","architecture","architecture-model","api","test-plan","contract-tests",
        "implementation-plan","code","automated-tests","quality-review","developer-review",
        "architecture-review","pr-review","deployment","runbook","release-review"],"Unexpected graph")
    require({x["role"]:x["contractSha256"] for x in me["roles"]}==role_hashes()
        and all(x["profile"]=="reasoning" for x in me["roles"]),"Unexpected runtime roles")
    active=calc.call("/v1/approvals/config")["active"]
    require(active["id"]==checks.POLICY_ID and active["sha256"]==checks.POLICY_SHA,"Frozen approval matrix changed")
    for doc,filename in checks.DOCS.items():
        path="local-pilot/knowledge/documents/"+filename
        digest=checks.sha(checks.committed(path))
        data=checks.request(checks.K,"/v1/documents/"+doc,"SDD_KNOWLEDGE_READ_TOKEN")
        require(data["sha256"]==digest and checks.sha(data["content"].encode())==digest
            and data["service"]=="calculator" and data["approvalRef"],"Active knowledge mismatch: "+doc)
    hits=checks.request(checks.K,"/v1/knowledge/search","SDD_KNOWLEDGE_READ_TOKEN",
        {"query":"calculatorpilot","service":"calculator","mode":"lexical","limit":8})
    require(set(checks.DOCS).issubset({h["documentId"] for h in hits["results"]}),"Knowledge retrieval incomplete")
    old=calc.call("/v1/workspace/runs/"+OLD)
    require(old["summary"]["status"]=="BLOCKED" and old["summary"]["workflowSha256"]==OLD_WORKFLOW
        and old["summary"]["graphVersion"]==1 and old["workflowCurrent"] is False,"Old run must remain historical")
    rows=calc.page()
    require(len(rows) in (1,2) and sum(r["id"]==OLD for r in rows)==1,"Unexpected workspace contents")
    candidates=[r for r in rows if r["id"]!=OLD]
    if candidates: require(candidates[0]["storyId"]==STORY_ID and candidates[0]["service"]=="calculator","Unexpected new run")
    return old,candidates

def waiting(run_id):
    detail=calc.call("/v1/workspace/runs/"+run_id)
    s=detail["summary"]
    require(s["graphVersion"]==3 and detail["workflowCurrent"] is True
        and s["storyId"]==STORY_ID and s["status"]=="WAITING_HUMAN"
        and s["approvalPhase"]=="STORY" and s["attempts"]==0 and s["step"]==0
        and s["contextPackageId"] is None and not detail["history"] and not detail["decisions"]
        and detail["creator"]=="submitter" and detail["service"]=="calculator"
        and detail["story"]==PAYLOAD["story"] and detail["externalApprovalRequired"] is False,
        "Expected untouched v3 story approval")
    view=calc.call("/v1/approvals/runs/"+run_id)
    require(view["synchronized"] and view["workflowCurrent"] and view["runVersion"]==s["version"],"Story approval not synchronized")
    require(view["pinnedPolicy"]["id"]==checks.POLICY_ID and view["pinnedPolicy"]["sha256"]==checks.POLICY_SHA,"Unexpected pinned matrix")
    state=view["stored"]["state"]
    require(set(state["activeKeys"])=={"story"},"Expected only story round")
    round_=next(r for r in state["rounds"] if r["id"]==state["activeKeys"]["story"])
    require(round_["status"]=="PENDING" and round_["revision"]["unit"]["type"]=="STORY","Story round must be pending")
    slots={s["role"]:s for s in round_["slots"]}
    require(set(slots)=={"analyst","product"} and slots["analyst"]["assignee"]=="analyst-reviewer"
        and slots["analyst"]["status"]=="PENDING" and bool(slots["analyst"]["taskId"])
        and slots["product"]["assignee"]=="product-owner" and slots["product"]["status"]=="WAITING",
        "Unexpected or already changed story approval tasks")
    inbox=calc.call("/v1/approvals/inbox","SDD_APPROVAL_ANALYST_TOKEN")
    require(any(x["runId"]==run_id and x["slot"]["taskId"]==slots["analyst"]["taskId"] for x in inbox["rows"]),
        "Analyst task missing from personal inbox")
    print("PASS: actual Flowable STORY round; analyst task PENDING, product owner WAITING")
    print("RUN:",run_id,STORY_ID,"phase",s["approvalPhase"],"model attempts",s["attempts"])
    return s

def stage():
    old,rows=preflight(False)
    if rows:
        run_id=rows[0]["id"]
        waiting(run_id)
        print("REUSE: existing untouched v3 story")
        return
    submit=calc.call("/v1/workspace/me",calc.SUBMIT)
    require(submit["id"]=="submitter" and submit["scope"]=="demo" and "create" in submit["permissions"] and not submit["workerEnabled"],"Unexpected submitter")
    result=calc.call("/v1/runs",calc.SUBMIT,PAYLOAD,201)
    run_id=result["id"]
    waiting(run_id)
    after,rows=preflight(False)
    require(after==old and len(rows)==1 and rows[0]["id"]==run_id,"Original run or workspace changed")
    print("PASS: new synthetic v3 story created; old run unchanged; no inference or human decision")

def verify(enabled):
    _,rows=preflight(enabled)
    require(len(rows)==1,"No staged v3 story")
    waiting(rows[0]["id"])

def status():
    me=calc.call("/v1/workspace/me")
    require(me["id"]=="operator" and me["scope"]=="demo","Unexpected operator")
    rows=calc.page()
    require(len(rows)==2 and sum(r["id"]==OLD for r in rows)==1,"Unexpected workspace")
    row=next(r for r in rows if r["id"]!=OLD)
    require(row["storyId"]==STORY_ID,"Unexpected new story")
    d=calc.call("/v1/workspace/runs/"+row["id"])
    s=d["summary"]
    require(d["workflowCurrent"] and s["graphVersion"]==3,"Not current v3 run")
    step=next((x["id"] for i,x in enumerate(d["steps"]) if i==s["step"]),"-")
    print("RUN:",s["id"],STORY_ID,"worker",me["workerEnabled"])
    print("STATE:",s["status"],"phase",s["approvalPhase"],"stage",s["stage"],"step",step,
        "attempts",s["attempts"],"version",s["version"])
    print("SNAPSHOT:",s["snapshotSha256"],"FAILURE:",s["failure"] or "-")
    for draft in d["history"]:
        v=draft.get("validation") or {}
        print("HISTORY:",draft["stepId"],"attempt",draft["attempt"],v.get("status"),"editedBy",draft.get("editedBy") or "-")
        for check in v.get("checks",[]):
            if check["status"] in ("FAIL","ERROR","NOT_RUN"):
                print("CHECK:",check["ruleId"],check["location"],check["status"],json.dumps(check["message"],ensure_ascii=True))
    view=calc.call("/v1/approvals/runs/"+s["id"])
    print("APPROVALS synchronized:",view["synchronized"])
    stored=view.get("stored")
    if stored:
        state=stored["state"]
        for r in state["rounds"]:
            if r["id"] in state["activeKeys"].values():
                print("ROUND:",r["revision"]["unit"]["type"],r["status"])
                for slot in r["slots"]:
                    if slot["status"] in ("PENDING","WAITING"):
                        print(slot["status"]+":",slot["role"],slot["assignee"])
    print("Read only; no approvals or retries performed.")

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=("stage","verify-staged","verify-enabled","status"))
    args=parser.parse_args()
    if args.action=="stage":stage()
    elif args.action=="verify-staged":verify(False)
    elif args.action=="verify-enabled":verify(True)
    else:status()
