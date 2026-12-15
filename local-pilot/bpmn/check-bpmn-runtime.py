"""Non-mutating HTTP acceptance. Never creates a run or prints a credential."""
import json
import hashlib
import os
import re
import time
from email.utils import parsedate_to_datetime
from urllib.request import build_opener, ProxyHandler, HTTPRedirectHandler, Request
from urllib.error import HTTPError
class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None
opener=build_opener(ProxyHandler({}),NoRedirect())
base="http://127.0.0.1:5180"
# A finite budget for the entire read-only acceptance, not unlimited polling.
RETRY_BUDGET=180
remaining_retry_seconds=RETRY_BUDGET
def retry_delay(header):
    if header:
        try:
            if header.isdigit():
                return max(1,int(header))
            return max(1,int(parsedate_to_datetime(header).timestamp()-time.time()+1))
        except (ValueError,TypeError,OverflowError):
            pass
    return 60

def get(path,token="",expected=200):
    headers={"Accept":"application/json"}
    if token:headers["Authorization"]="Bearer "+token
    global remaining_retry_seconds
    for attempt in range(3):
        retry_after=None
        try:
            with opener.open(Request(base+path,headers=headers,method="GET"),timeout=30) as resp:
                code=resp.status;raw=resp.read(2097153)
        except HTTPError as exc:
            with exc:
                code=exc.code;raw=exc.read(65536);retry_after=exc.headers.get("Retry-After")
        if code!=429 or expected==429 or attempt==2:
            break
        delay=retry_delay(retry_after)
        if delay>remaining_retry_seconds:
            break
        remaining_retry_seconds-=delay
        print(f"RETRY: GET {path} -> 429; backoff {delay}s; remaining retry budget {remaining_retry_seconds}s",flush=True)
        time.sleep(delay)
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

EXECUTORS = {"analyst", "architect", "lead", "developer", "qa", "sdet", "devops", "operations"}
SPECIALIZATIONS = {"frontend": "developer"}


def digest(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def check_passports(team, catalog, passports):
    """Model assignments and professional passports are separate sets."""
    defaults = catalog["defaults"]
    if defaults["kaneo"]["teamId"] != team or passports["teamId"] != team:
        raise RuntimeError("Product passport team mismatch")
    if set(defaults["models"]) != EXECUTORS:
        raise RuntimeError("Project catalog model assignments mismatch")
    if catalog["profile"] != passports["executionProfile"]:
        raise RuntimeError("Product passport execution profile mismatch")

    rows = passports["roles"]
    roles = {row["role"]: row for row in rows}
    expected = EXECUTORS.union(SPECIALIZATIONS)
    if len(rows) != len(roles):
        raise RuntimeError("Duplicate role passport")
    if set(roles) != expected:
        missing = ",".join(sorted(expected.difference(roles))) or "none"
        raise RuntimeError(f"Role passports mismatch: missing={missing}, unexpected={len(set(roles)-expected)}")
    for role, row in roles.items():
        if not row["contract"].strip() or digest(row["contract"]) != row["contractSha256"]:
            raise RuntimeError(f"Role passport contract mismatch: {role}")
    if not passports["teamContract"].strip() or digest(passports["teamContract"]) != passports["teamContractSha256"]:
        raise RuntimeError("Team contract mismatch")
    for role, owner in SPECIALIZATIONS.items():
        for field in ("profile", "modelRevision", "modelSha256", "reviewer"):
            if not roles[role].get(field) or roles[role][field] != roles[owner].get(field):
                raise RuntimeError(f"Role passport {role} must share {field} with {owner}")
    print(f"PASS: {len(roles)} role passports, {len(EXECUTORS)} model assignments, shared frontend binding")


def main():
    operator=os.environ["SDD_BPMN_OPERATOR_TOKEN"];analyst=os.environ["SDD_BPMN_ANALYST_TOKEN"]
    get("/v1/bpmn/me",expected=401)
    auth=get("/v1/auth/config")
    local=os.environ.get("SDD_KEYCLOAK_LOCAL")=="true"
    if local:
        from local_keycloak import read_seed, owned, login, ISSUER
        if auth!={"mode":"keycloak","issuer":ISSUER,"clientId":"sdd-workspace"}:
            raise RuntimeError("Unexpected local SSO configuration")
        seed=read_seed()
        if not owned(seed):raise RuntimeError("Local Keycloak unavailable")
        get("/v1/bpmn/me",operator,401)
        operator=login(seed,"operator")
        analyst=login(seed,"analyst-reviewer")
    elif auth.get("mode")!="pilot":
        raise RuntimeError("Unexpected authentication mode")
    for token,actor in ((operator,"operator"),(analyst,"analyst-reviewer")):
        who=get("/v1/bpmn/me",token)
        if who["id"]!=actor or who["scope"]!="demo":raise RuntimeError("Incorrect identity")
        areas=get("/v1/bpmn/teams",token)
        if len(areas)!=1 or areas[0]["editable"]!=(actor=="operator"):raise RuntimeError("Unexpected team grant")
        team=areas[0]["id"]
        if os.environ.get("SDD_BPMN_ACCEPTANCE_TEAM") and team!=os.environ["SDD_BPMN_ACCEPTANCE_TEAM"]:
            raise RuntimeError("Team differs from the admitted manifest")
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
            token=login(seed,client["id"]) if local else client["token"]
            who=get("/v1/bpmn/me",token)
            if who["id"]!=client["id"] or set(who["permissions"])!=set(client["permissions"]):raise RuntimeError("Product identity mismatch")
            teams=get("/v1/bpmn/teams",token)
            if len(teams)!=1 or teams[0]["id"]!=team or teams[0]["editable"]!=(client["id"]=="operator"):
                raise RuntimeError("Product team grant mismatch")
        print("PASS: product identity/grant readback (12 identities); no product work invoked")
        role_path="/v1/bpmn/teams/"+team+"/roles"
        if local:
            operator=login(seed,"operator")
            analyst=login(seed,"analyst-reviewer")
        passports=get(role_path,operator)
        catalog=get(root+"/runtime/passports",operator)
        get(root+"/runtime/passports",analyst,403)
        check_passports(team, catalog, passports)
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
