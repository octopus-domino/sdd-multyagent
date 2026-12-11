"""Non-mutating HTTP acceptance. Never creates a run or prints a credential."""
import json
import os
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
    if code!=expected or len(raw)>2097152:raise RuntimeError(f"{path}: HTTP {code}, expected {expected}")
    return json.loads(raw)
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
    extra = json.loads(os.environ.get("SPRING_APPLICATION_JSON","{}"))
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
    print("PASS: isolated BPMN HTTP; real Kaneo areas/projects; two baseline identities; cross-team access refused")
if __name__=="__main__":main()
