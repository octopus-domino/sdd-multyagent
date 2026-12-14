"""Resolve a synthetic product by read-only queries. Never persist credentials."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import urllib.request
from urllib.error import HTTPError, URLError

PILOT = Path(__file__).resolve().parents[1]
PUBLIC = "octopus-domino/sdd-calculator-pilot"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def get(base, path, key):
    headers = {"Accept":"application/json","Authorization":"Bearer "+os.environ[key],
               "User-Agent":"sdd-local-pilot"}
    opener = urllib.request.build_opener(NoRedirect(),urllib.request.ProxyHandler({}))
    try:
        with opener.open(urllib.request.Request(base+path, headers=headers),timeout=20) as res:
            data = res.read(4194305)
            if len(data)>4194304:
                raise RuntimeError("Directory response too large")
            return json.loads(data)
    except HTTPError as exc:
        raise RuntimeError(f"{key} HTTP {exc.code} on {path.split('?')[0]}") from None
    except URLError:
        raise RuntimeError("Service unavailable: "+base) from None


def kaneo(path, write=False):
    return get("http://127.0.0.1:8095/api/",path,"SDD_BPMN_KANEO_WRITE_TOKEN" if write else "KANEO_API_KEY")


def choose(label, items, field):
    if not items:
        raise RuntimeError("No matching entries: "+label)
    if len(items)==1:
        return items[0]
    for i, row in enumerate(items,1):
        print(i, str(row[field])[:120])
    return items[int_in_range(label,len(items))-1]


def int_in_range(label, count):
    while True:
        value=input(label+" (1-"+str(count)+"): ").strip()
        if value.isdecimal() and 1<=int(value)<=count:
            return int(value)


def identifier(value):
    if not isinstance(value,str) or not re.fullmatch("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}",value):
        raise RuntimeError("Unexpected identifier")
    return value


def board():
    team=identifier(choose("Kaneo workspace",kaneo("workspace"),"name")["id"])
    projects=[p for p in kaneo("project?workspaceId="+team) if p["workspaceId"]==team and not p.get("archivedAt")]
    project=identifier(choose("Calculator project",projects,"name")["id"])
    if kaneo("project/"+project,True)["workspaceId"]!=team:
        raise RuntimeError("Write credential is bound to another workspace")
    data=kaneo("task/tasks/"+project+"?page=1&limit=30")["data"]
    if data["id"]!=project or data["workspaceId"]!=team:
        raise RuntimeError("Board identity mismatch")
    columns=data["columns"]
    active=[c for c in columns if c.get("isFinal") is False]
    final=[c for c in columns if c.get("isFinal") is True]
    def column(label, choices, preferred):
        candidates=[c for c in choices if c["slug"]==preferred]
        return identifier(choose(label,candidates or choices,"slug")["slug"])
    tasks=data.get("plannedTasks",[])+[t for c in active for t in c.get("tasks",[])]
    task=choose("Story assigned to the pilot operator",tasks,"title")
    row=kaneo("task/"+identifier(task["id"]))
    if row["workspaceId"]!=team or row["projectId"]!=project or not row.get("userId"):
        raise RuntimeError("Assign the selected Calculator task to your Kaneo user first")
    return dict(teamId=team,projectId=project,openStatus=column("Open",active,"to-do"),
                reworkStatus=column("Rework",active,"in-progress"),doneStatus=column("Done",final,"done")),identifier(row["userId"])


def repository():
    name=input("Dedicated GitHub repository owner/name ["+PUBLIC+"]: ").strip() or PUBLIC
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,100}/[a-zA-Z0-9_.-]{1,100}", name) or name.lower()=="octopus-domino/sdd-multyagent":
        raise RuntimeError("Expected a separate pilot repository")
    def github(path):
        return get("https://api.github.com/repos/"+name,path,"SDD_BPMN_GITHUB_TOKEN")
    repo=github("")
    single=name==PUBLIC and repo["id"]==1492867049 and repo["private"] is False
    if not single and not repo["private"]:
        raise RuntimeError("Only the designated public pilot or a private repository is allowed")
    if repo["full_name"].lower()!=name.lower() or repo["archived"] or not repo.get("permissions",{}).get("push"):
        raise RuntimeError("Repository identity or write access not confirmed")
    branch=identifier(repo["default_branch"])
    sha=github("/branches/"+branch)["commit"]["sha"]
    if not re.fullmatch("[a-f0-9]{40}",sha):
        raise RuntimeError("Missing base commit")
    tree=github("/git/trees/"+sha+"?recursive=1")
    if tree.get("truncated") or any(entry["path"].split("/")[0] in {"src",".github","openspec","pom.xml"}
                                    for entry in tree["tree"]):
        raise RuntimeError("Choose a dedicated repository initialized with README only")
    reviewer="octopus-domino" if single else input("Independent GitHub reviewer login: ").strip()
    if not re.fullmatch("[a-zA-Z0-9-]{1,39}",reviewer):
        raise RuntimeError("Invalid reviewer or base commit")
    return dict(repository=name,repositoryId=repo["id"],baseBranch=branch,baseSha=sha,reviewers=[reviewer],
                acceptance="SINGLE_OPERATOR_PILOT" if single else "REVIEW",allowPublicSynthetic=single)


def build(admission):
    head=subprocess.check_output(["git","rev-parse","HEAD"],text=True).strip()
    if admission["sourceCommit"]!=head:
        raise RuntimeError("Image admission belongs to another commit")
    config=json.loads((PILOT/"bpmn/product-manifest.example.json").read_text(encoding="utf-8"))
    model,=[m for m in get("http://127.0.0.1:8088","/v1/models","SDD_GATEWAY_CHAT_TOKEN")["data"]
            if m["id"]=="reasoning" and m["capability"]=="CHAT" and m["maxOutputTokens"]>=8192]
    selected,user=board()
    selected["assignees"]=dict.fromkeys(config["kaneo"]["assignees"],user)
    config.update(teamId=selected["teamId"],projectId=selected["projectId"],
                  sourceCommit=head,kaneo=selected,github=repository(),sandboxImageId=admission["javaImageId"],
                  admissionPolicySha256=admission["policySha256"])
    config["modelPins"]={r:dict(profile=model["id"],revision=model["revision"],sha256=model["sha256"])
                         for r in config["modelPins"]}
    if "REPLACE" in json.dumps(config):
        raise RuntimeError("Unresolved manifest fields")
    return config


if __name__=="__main__":
    try:
        target=Path(sys.argv[2])
        result=build(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8")))
        print(json.dumps(result,indent=2))
        if input("Type ADMIT CALCULATOR to enable the synthetic pilot with these bindings: ").strip()!="ADMIT CALCULATOR":
            sys.exit("Not admitted")
        with target.open("x", encoding="utf-8") as file:
            json.dump(result,file,indent=2)
    except Exception as exc:
        sys.exit(str(exc) if isinstance(exc,RuntimeError) else "Cannot confirm product configuration: "+type(exc).__name__)
