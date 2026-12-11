"""Non-mutating HTTP acceptance. Never creates a run or prints a credential."""
import json
import hashlib
import os
import re
from urllib.request import build_opener, ProxyHandler, HTTPRedirectHandler, Request
from urllib.error import HTTPError
class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None
opener=build_opener(ProxyHandler({}),NoRedirect())
base="http://127.0.0.1:5180"
def get(path,token="",expected=200):
    headers={"Accept":"application/json"}
    if token:headers["Authorization"]="Bearer "+token
    try:
        with opener.open(Request(base+path,headers=headers),timeout=30) as resp:
            code=resp.status;raw=resp.read(2097153)
    except HTTPError as exc:
        code=exc.code;raw=exc.read(65536)
    if len(raw)>2097152:raise RuntimeError(f"{path}: response too large")
    try:
        payload=json.loads(raw)
    except (ValueError, UnicodeError):
        raise RuntimeError(f"{path}: HTTP {code}, invalid JSON response") from None
    if code!=expected:
        reason=payload.get("code","") if isinstance(payload,dict) else ""
        safe=reason if isinstance(reason,str) and re.fullmatch(r"[a-z0-9-]{1,100}",reason) else "unavailable"
        raise RuntimeError(f"{path}: HTTP {code}, expected {expected}; code={safe}")
    print(f"PASS: GET {path} -> {code}",flush=True)
    return payload
def main():
    operator=os.environ["SDD_BPMN_OPERATOR_TOKEN"];analyst=os.environ["SDD_BPMN_ANALYST_TOKEN"]
    get("/v1/bpmn/me",expected=401)
    for token,actor in ((operator,"operator"),(analyst,"analyst-reviewer")):
        who=get("/v1/bpmn/me",token)
        if who["id"]!=actor or who["scope"]!="demo":raise RuntimeError("Incorrect identity")
        areas=get("/v1/bpmn/teams",token)
        if len(areas)!=1 or areas[0]["editable"]!=(actor=="operator"):raise RuntimeError("Unexpected team grant")
        team=areas[0]["id"]
        catalog=get("/v1/bpmn/templates",token)
        if not any(x["id"]=="SDD_KaneoIntakeCheck" for x in catalog):raise RuntimeError("Diagnostic template missing")
        root="/v1/bpmn/teams/"+team
        get(root+"/drafts",token)
        get(root+"/runtime/publications",token)
        get(root+"/runtime/instances",token)
        get("/v1/bpmn/teams/nonexistent-team/drafts",token,403)
        if actor=="operator":get(root+"/runtime/projects",token)
    extra = json.loads(os.environ.get("SPRING_APPLICATION_JSON") or "{}")
    if extra.get("sdd",{}).get("bpmn",{}).get("product",{}).get("enabled"):
        clients=extra["pilot"]["access"]["clients"]
        if len(clients)!=12:raise RuntimeError("Product identity count mismatch")
        for client in clients:
            token=client["token"]
            who=get("/v1/bpmn/me",token)
            if who["id"]!=client["id"] or set(who["permissions"])!=set(client["permissions"]):raise RuntimeError("Product identity mismatch")
            teams=get("/v1/bpmn/teams",token)
            if len(teams)!=1 or teams[0]["id"]!=team or teams[0]["editable"]!=(client["id"]=="operator"):
                raise RuntimeError("Product team grant mismatch")
        print("PASS: product identity/grant readback (12 identities); no product work invoked")
        role_path="/v1/bpmn/teams/"+team+"/roles"
        passports=get(role_path,operator)
        expected_roles={"analyst","architect","lead","developer","qa","sdet","devops","operations"}
        def digest(value):
            return hashlib.sha256(value.encode("utf-8")).hexdigest()
        if (passports["teamId"]!=team or len(passports["roles"])!=8 or
            {r["role"] for r in passports["roles"]}!=expected_roles or
            any(not r["contract"].strip() or digest(r["contract"])!=r["contractSha256"] for r in passports["roles"]) or
            digest(passports["teamContract"])!=passports["teamContractSha256"]):
            raise RuntimeError("Product passport readback mismatch")
        get("/v1/bpmn/teams/nonexistent-team/roles",operator,403)
        get("/v1/workspace/knowledge/documents?offset=0",operator)
        for doc in ("CALC-SCOPE","CALC-ENGINEERING","CALC-QUALITY"):
            row=get("/v1/workspace/knowledge/documents/"+doc,analyst)
            if row["documentId"]!=doc or digest(row["content"])!=row["sha256"]:
                raise RuntimeError("Active knowledge readback mismatch")
        get("/v1/workspace/knowledge/documents/CALC-SCOPE/history?offset=0",analyst,403)
        print("PASS: exact product passports and active knowledge readback; no mutation")
    print("PASS: isolated BPMN HTTP; real Kaneo areas/projects; two baseline identities; cross-team access refused")
if __name__=="__main__":
    try:
        main()
    except RuntimeError as error:
        print("FAIL: "+str(error),flush=True)
        raise SystemExit(1) from None
    except Exception as error:
        # Never print a raw body, credential, or upstream exception message.
        print("FAIL: acceptance check "+type(error).__name__,flush=True)
        raise SystemExit(1) from None
