"""Учебные полномочия. Запрещено использовать сценарий на рабочей БД."""
import copy
import os

ADMIN = "SDD_ORCHESTRATOR_OPERATE_TOKEN"
SUBMIT = "SDD_ORCHESTRATOR_SUBMIT_TOKEN"
ASSIGNEES = {"product":"product-owner","analyst":"analyst-reviewer","architect":"design-approver",
             "lead":"it-lead","developer":"developer","peer":"independent-developer","qa":"quality-approver",
             "sdet":"sdet","devops":"devops","operations":"release-approver","security":"security-reviewer"}
TOKENS = {"product-owner":"SDD_APPROVAL_PRODUCT_TOKEN","analyst-reviewer":"SDD_APPROVAL_ANALYST_TOKEN",
          "design-approver":"SDD_ORCHESTRATOR_DESIGN_TOKEN","it-lead":"SDD_ORCHESTRATOR_LEAD_TOKEN",
          "developer":"SDD_WORKSPACE_DEVELOPER_TOKEN","independent-developer":"SDD_APPROVAL_PEER_TOKEN",
          "quality-approver":"SDD_ORCHESTRATOR_QUALITY_TOKEN","sdet":"SDD_WORKSPACE_SDET_TOKEN",
          "devops":"SDD_WORKSPACE_DEVOPS_TOKEN","release-approver":"SDD_ORCHESTRATOR_RELEASE_TOKEN",
          "security-reviewer":"SDD_APPROVAL_SECURITY_TOKEN","qa-delegate":"SDD_APPROVAL_QA_DELEGATE_TOKEN"}

def guard():
    if os.environ.get("SDD_APPROVAL_TEST_CONFIRM") != "DISPOSABLE_SYNTHETIC_DB":
        raise RuntimeError("Only disposable synthetic DB: set SDD_APPROVAL_TEST_CONFIRM explicitly")

def ensure_policy(call, base):
    guard()
    config=call(base,"/v1/approvals/config",ADMIN)
    if config["active"] is not None:
        assert config["active"]["config"]["assignees"]==ASSIGNEES, "Unexpected test policy"
        return config["active"]
    rules=copy.deepcopy(config["defaults"])
    rules["REQUIREMENTS"].update(mode="SEQUENTIAL",dueHours=1,reminderMinutes=60)
    data={"expectedActive":None,"config":{"rules":rules,"assignees":ASSIGNEES}}
    call(base,"/v1/approvals/policies",SUBMIT,data,403)
    invalid=copy.deepcopy(data);invalid["config"]["rules"]["CODE"]["reviewers"]=["peer"]
    call(base,"/v1/approvals/policies",ADMIN,invalid,400)
    result=call(base,"/v1/approvals/policies",ADMIN,data,201)
    call(base,"/v1/approvals/policies",ADMIN,data,409)
    definition=call(base,"/v1/approvals/policies/"+result["id"],ADMIN)
    assert definition["dmn"] and definition["parallelBpmn"] and definition["sequentialBpmn"]
    return result

def current_rounds(view):
    state=view["stored"]["state"]
    ids=set(state["activeKeys"].values())
    return [r for r in state["rounds"] if r["id"] in ids]

def complete_approvals(call, base, run_id, exercise=False):
    """Решения только через настоящие HTTP задачи конкретных тестовых людей."""
    guard()
    path="/v1/approvals/runs/"+run_id
    view=call(base,path+"/sync",SUBMIT,{})
    exercised=False
    for _ in range(250):
        rounds=current_rounds(view)
        assert rounds and all(r["status"] in ("PENDING","APPROVED") for r in rounds)
        if all(r["status"]=="APPROVED" for r in rounds):
            if exercise: assert exercised, "No QA task exercised"
            return view
        pending=[(r,s) for r in rounds for s in r["slots"] if r["status"]=="PENDING" and s["status"]=="PENDING"]
        assert pending, "Missing pending Flowable task"
        if exercise and not exercised:
            qa=[(r,s) for r,s in pending if s["role"]=="qa" and s["assignee"]=="quality-approver" and r["route"]["delegation"]]
            if qa:
                r,s=qa[0]
                task=path+"/tasks/"+s["taskId"]
                data={"revisionSha256":r["revision"]["revisionSha256"],"decision":"APPROVE","comment":"Synthetic approval"}
                call(base,task+"/decision",SUBMIT,data,403)
                call(base,task+"/decision",TOKENS[s["assignee"]],dict(data,revisionSha256="0"*64),409)
                call(base,task+"/delegate",TOKENS[s["assignee"]],dict(revisionSha256=data["revisionSha256"],assignee="qa-delegate",reason="Synthetic delegation"))
                call(base,task+"/decision",TOKENS[s["assignee"]],data,403)
                inbox=call(base,"/v1/approvals/inbox",TOKENS["qa-delegate"])
                assert any(x["slot"]["taskId"]==s["taskId"] for x in inbox["rows"])
                view=call(base,task+"/decision",TOKENS["qa-delegate"],data)
                call(base,task+"/decision",TOKENS["qa-delegate"],data,409)
                exercised=True
                continue
        r,s=pending[0]
        if s["role"]==r["route"]["owner"]:
            assert all(x["status"]=="APPROVE" for x in r["slots"] if x["role"]!=s["role"])
        data={"revisionSha256":r["revision"]["revisionSha256"],"decision":"APPROVE","comment":"Synthetic only"}
        if s["role"]==r["route"]["owner"] and r["route"]["externalEvidence"]:
            call(base,path+"/tasks/"+s["taskId"]+"/decision",TOKENS[s["assignee"]],data,409)
            data["externalRef"]="SYNTHETIC-ONLY"
        view=call(base,path+"/tasks/"+s["taskId"]+"/decision",TOKENS[s["assignee"]],data)
    raise AssertionError("Approval task budget exhausted")
