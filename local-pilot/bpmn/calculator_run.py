"""Resumable, additive Calculator pilot. Never edit a previous board, passport or instance."""
import json
import os
from pathlib import Path
import re
import sys
import urllib.request
from urllib.error import HTTPError, URLError
from uuid import uuid4
from xml.sax.saxutils import quoteattr

TEMPLATE = "SDD_Pilot_Focused_Overview"
CONTEXT_TEMPLATE = "SDD_Pilot_Context_Overview"
LEGACY_TEMPLATE = "SDD_Pilot_Decisions_Overview"
REPO = "octopus-domino/sdd-calculator-pilot"
READ, WRITE = "KANEO_API_KEY", "SDD_BPMN_KANEO_WRITE_TOKEN"
GIT, OP = "SDD_BPMN_GITHUB_TOKEN", "SDD_BPMN_OPERATOR_TOKEN"
BASE = {READ:"http://127.0.0.1:8095/api/", WRITE:"http://127.0.0.1:8095/api/",
        GIT:"https://api.github.com/repos/"+REPO, OP:"http://127.0.0.1:5180/v1/bpmn/teams/"}
STORY = """Как пользователь хочу выполнять сложение, вычитание, умножение и деление двух чисел в браузере и через REST API.
Нужны работающий адаптивный интерфейс с двумя подписанными полями, выбором операции, скруглённой кнопкой и областью результата, а также единая серверная логика для обоих клиентов.
Поддержать отрицательные и дробные числа. Понятно объяснять пустой ввод, неверное число и деление на ноль. Согласовать точность, округление и диапазоны в ТЗ.
Для приёмки нужны расчёт с клавиатуры, доступные сообщения об ошибках и повтор после исправления. В Chromium проверить мобильную и настольную ширину и совпадение ответов UI и API, включая 8 / 2 и 8 / 0. Одного макета недостаточно."""

PRIOR_OBJECT_MEMORY = dict(contextMode="COMPACT",strategy="OBJECT",mcpReads="16",
                     reuse="true",targetedReview="true",verifyChanges="true")


OBJECT_MEMORY = dict(PRIOR_OBJECT_MEMORY, operationBudget="350000", stageBudget="700000", storyBudget="4000000")


def require(ok, message):
    if not ok:
        raise RuntimeError(message)

def ident(value):
    require(isinstance(value,str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}",value), "Invalid ID")
    return value

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args):
        return None

class Rejected(RuntimeError):
    """An explicit permission or payload refusal, safe to correct and retry."""

def api(key,path,body=None):
    require(key!=GIT or body is None,"GitHub is read-only during setup")
    data=None if body is None else json.dumps(body,ensure_ascii=False).encode()
    req=urllib.request.Request(BASE[key]+path,data,headers={"Authorization":"Bearer "+os.environ[key],
        "Accept":"application/json","Content-Type":"application/json","User-Agent":"sdd-calculator"})
    try:
        with urllib.request.build_opener(NoRedirect(),urllib.request.ProxyHandler({})).open(req,timeout=90) as response:
            raw=response.read(12_000_001)
            require(len(raw)<=12_000_000,"Response too large")
            return json.loads(raw)
    except HTTPError as exc:
        try:
            code=ident(json.loads(exc.read(4096)).get("code"))
        except (ValueError,RuntimeError,AttributeError):
            code="request-failed"
        error_type=Rejected if exc.code in (400,401,403,422) else RuntimeError
        raise error_type(f"{key} {req.get_method()} {path}: HTTP {exc.code} {code}") from None
    except (TimeoutError,URLError,OSError):
        raise RuntimeError(f"{key} {req.get_method()} {path}: connection failed. Resume with the SAME key.") from None

def save(path,value):
    temp=path.with_suffix(".tmp")
    temp.write_text(json.dumps(value,ensure_ascii=False,indent=2),encoding="utf-8")
    temp.replace(path)

def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))

def verify(config):
    board=config["kaneo"]
    team=ident(config["teamId"])
    old=ident(config["projectId"])
    require(config["service"]=="calculator" and config["scope"]=="demo" and
            team==board["teamId"] and old==board["projectId"],"Wrong pilot")
    require(len(set(board["assignees"].values()))==1,"Expected a single pilot operator")
    git=config["github"]
    require(git["repository"]==REPO and git["repositoryId"]==1492867049 and git["allowPublicSynthetic"] is True
            and git["acceptance"]=="SINGLE_OPERATOR_PILOT","Expected admitted synthetic Calculator")
    repo=api(GIT,"")
    require(repo["id"]==git["repositoryId"] and repo["full_name"]==REPO and not repo["archived"]
            and repo["permissions"]["push"],"Check GitHub repository access")
    sha=git["baseSha"]
    require(re.fullmatch("[a-f0-9]{40}",sha) and api(GIT,"/git/ref/heads/"+ident(git["baseBranch"]))["object"]["sha"]==sha,
            "Base branch moved. Old history preserved. Check the admitted base.")
    tree=api(GIT,"/git/trees/"+sha+"?recursive=1")
    require(not tree["truncated"] and not any(e["path"].split("/")[0] in {"src","openspec","pom.xml",".github"}
            for e in tree["tree"]),"Git base already contains development files")
    for key in (READ,WRITE):
        current=api(key,"project/"+old)
        require(current["id"]==old and current["workspaceId"]==team,"Kaneo credentials do not match")
    return team

def prepare(folder,key,source,preview=False):
    config=read(source)
    team=verify(config)
    name="Calculator "+key
    title="Веб-калькулятор · "+key
    journal=folder/"run.json"
    state=read(journal) if journal.exists() else {}
    projects=api(READ,"project?workspaceId="+team)
    matches=[p for p in projects if p["slug"].upper()==key or p["name"]==name]
    print("Kaneo:",team," / ",name," | Git base:",config["github"]["baseSha"])
    if not state:
        require(not matches,"Project already exists. Choose a new key.")
        if preview:
            print("Preview only. New board, one story, BPMN v7, COMPACT + OBJECT, MCP 16, new passport v1.")
            return
        state={k:str(uuid4()) for k in ("draft","publication","passport","run")}
        state.update(source=str(source),team=team,key=key,original=config["projectId"],templateRevision=7,objectMemory=True,budgetVersion=1)
        save(journal,state)
    require(state["source"]==str(source) and state["original"]==config["projectId"] and state["team"]==team
            and state["key"]==key,"Unexpected source or key")
    if preview:
        print("Existing preparation. BPMN v%d. Run ID:" % state.get("templateRevision",5),state["run"])
        return
    if not matches:
        require("project" not in state,"Existing project disappeared")
        project=api(WRITE,"project",dict(workspaceId=team,name=name,slug=key,icon="calculator"))
    else:
        require(len(matches)==1,"Ambiguous project")
        project=matches[0]
    pid=ident(project["id"])
    require(pid!=config["projectId"] and pid==state.get("project",pid) and project["name"]==name
            and project["slug"].upper()==key and project["workspaceId"]==team and not project.get("archivedAt"),"Unexpected project")
    state["project"]=pid
    save(journal,state)
    if state.get("story") and (folder/"product.json").exists():
        row=api(READ,"task/"+ident(state["story"]))
        require(row["projectId"]==pid and row["workspaceId"]==team and
                read(folder/"product.json")["projectId"]==pid,"Saved project mismatch")
        print("Resuming:",pid,"Story:",state["story"])
        return
    board=api(READ,"task/tasks/"+pid+"?page=1&limit=30")
    data=board["data"]
    require(data["id"]==pid and data["workspaceId"]==team and board["pagination"]["totalPages"]<=1,"Unexpected board")
    columns={c["slug"]:c["isFinal"] for c in data["columns"]}
    require(all(columns.get(k) is False for k in ("to-do","in-progress")) and columns.get("done") is True,
            "Check default columns to-do, in-progress, done")
    tasks=data["plannedTasks"]+[t for c in data["columns"] for t in c["tasks"]]
    require(len(tasks)<=1,"Board already contains other tasks")
    user=ident(config["kaneo"]["assignees"]["analyst"])
    payload=dict(title=title,description=STORY,priority="no-priority",status="to-do",userId=user)
    if not tasks:
        require("story" not in state and not state.get("posting"),"Unconfirmed story. Check the board before retrying.")
        state["posting"]=True
        save(journal,state)
        try:
            tasks=[api(WRITE,"task/"+pid,payload)]
        except Rejected:
            state["posting"]=False
            save(journal,state)
            raise
    story=ident(tasks[0]["id"])
    row=api(READ,"task/"+story)
    require(story==state.get("story",story) and row["id"]==story and row["projectId"]==pid and row["workspaceId"]==team
            and all(row.get(k)==v for k,v in payload.items()),"Story readback mismatch")
    state.update(story=story,posting=False)
    save(journal,state)
    config["projectId"]=pid
    config["kaneo"].update(projectId=pid,openStatus="to-do",reworkStatus="in-progress",doneStatus="done")
    candidate=folder/"product.json"
    if not candidate.exists():
        save(candidate,config)
    require(read(candidate)["projectId"]==pid,"Manifest mismatch")
    print("New board:",pid,"Story:",story)

def compact(xml):
    lines=xml.splitlines(keepends=True)
    pins=[i for i,line in enumerate(lines) if 'sdd:operationKey="knowledge.pin"' in line]
    require(len(pins)==1,"Missing or ambiguous knowledge.pin")
    i=pins[0]
    require(lines[i].count('sdd:settings="{}"')==1,"Unexpected pin settings")
    settings=dict(contextMode="COMPACT",strategy="GRAPH",reuse="true",targetedReview="true",verifyChanges="true")
    lines[i]=lines[i].replace('sdd:settings="{}"',"sdd:settings="+quoteattr(json.dumps(settings,separators=(",",":"))))
    return "".join(lines)

def runtime(folder,start=False):
    state=read(folder/"run.json")
    config=read(folder/"product.json")
    team=ident(state["team"])
    pid=ident(state["project"])
    require(config["teamId"]==team and config["projectId"]==pid,"Manifest mismatch")
    def call(path,body=None):
        return api(OP,team+path,body)
    def rt(path,body=None):
        return call("/runtime"+path,body)
    catalog=rt("/passports")
    default=catalog["defaults"]
    git=default["github"]
    require(default["kaneo"]["projectId"]==pid and default["kaneo"]["teamId"]==team and
            git["repository"]==REPO and git["baseSha"]==config["github"]["baseSha"] and
            git["baseBranch"]==config["github"]["baseBranch"] and git["acceptance"]=="SINGLE_OPERATOR_PILOT",
            "Wrong live pilot. Prepare this key first.")
    draft,pub,passport,run=(ident(state[k]) for k in ("draft","publication","passport","run"))
    revision=state.get("templateRevision",5)  # Existing v5 journals predate this field.
    require(revision in (5,6,7),"Unsupported BPMN template revision")
    template={5:LEGACY_TEMPLATE,6:CONTEXT_TEMPLATE,7:TEMPLATE}[revision]
    memory=OBJECT_MEMORY if state.get("budgetVersion")==1 else PRIOR_OBJECT_MEMORY
    project=next((x for x in catalog["projects"] if x["id"]==passport),None)
    if not start and project is None:
        row=call("/clone",dict(id=draft,templateId=template,templateRevision=revision))
        require(row["id"]==draft and row["templateId"]==template and row["templateRevision"]==revision,"Wrong draft")
        original=(Path(__file__).resolve().parents[2]/"architecture/bpmn"/(template+".bpmn")).read_text(encoding="utf-8")
        xml=original if revision>=6 else compact(original)
        name="Calculator "+state["key"]+" · SDLC v"+str(revision)
        # ProcessDraftStore clones every member at v0. Only the root is saved.
        if row["version"]==0:
            require(row["xml"].replace("\r\n","\n")==original,"Template differs from local source")
            row=call("/drafts/"+draft,dict(name=name,xml=xml,expectedVersion=0))
        # Resume after a successful save only if this is still the exact prepared root.
        require(row["id"]==draft and row["version"]==1,
                f"Expected prepared root v1, received v{row['version']}. Review draft in UI.")
        require(row["name"]==name,"Draft name changed. Review in UI.")
        require(row["xml"].replace("\r\n","\n")==xml,"Draft XML changed. Review in UI.")
        check=rt("/drafts/"+draft+"/check")
        versions=check["versions"]
        require(versions.get(draft)==1 and all(v==0 for k,v in versions.items() if k!=draft),
                "BPMN package changed. Expected root v1 and child drafts v0. Review in UI.")
        require(check["ready"],"BPMN admission failed. Review package in UI.")
        published=rt("/drafts/"+draft+"/publish",dict(id=pub,expectedVersion=1,expectedVersions=versions))
        require(published["id"]==pub and published["profile"]==catalog["profile"] and
                published["draftId"]==draft,"Incompatible publication")
        practice=default["practice"]
        settings=dict(name="Calculator "+state["key"],service="calculator",query=default["query"],
                      purpose=practice["purpose"],technology=practice["technology"]+" HTML, CSS, JavaScript, Chromium.",
                      extras=practice["extras"],checks=[],repository=REPO,branch=git["baseBranch"],
                      reviewers=", ".join(git["reviewers"]),focus=default["focus"],
                      profiles={k:v["profile"] for k,v in default["models"].items()})
        if state.get("objectMemory"):
            settings["memory"]=memory.copy()
        for k in ("projectId","openStatus","reworkStatus","doneStatus","assignees"):
            settings[k]=default["kaneo"][k]
        project=rt("/passports",dict(id=passport,expectedVersion=0,publicationId=pub,settings=settings,synthetic=True))
    require(project and project["version"]==1 and project["id"]==passport and
            project["settings"]["publicationId"]==pub and project["settings"]["kaneo"]==default["kaneo"]
            and project["settings"]["github"]==git,"Missing or modified passport. Check the project.")
    if state.get("objectMemory"):
        require(project["settings"].get("memory")==memory,"Unexpected object memory policy. Start blocked.")
    print("SDLC v%d. Passport v1:" % revision,passport,"Publication:",pub)
    if not start:
        return
    story=ident(state["story"])
    existing=[i for i in rt("/instances") if i["storyId"]==story or i["id"]==run]
    if existing:
        require(len(existing)==1 and existing[0]["id"]==run,"Story already launched from another session")
        result=rt("/instances/"+run)
    else:
        require(any(s["id"]==story for s in rt("/projects/"+pid+"/stories?page=1")["rows"]),"Story missing")
        result=rt("/instances",dict(id=run,storyId=story,publicationId=pub,projectId=passport,version=1))
    row=result["instance"]
    require(row["id"]==run and row["storyId"]==story and row["publicationId"]==pub and
            result["project"]["snapshot"]["projectId"]==passport,"Run readback mismatch")
    print("Run:",run,row["state"],"Automatic dispatch:",result["automaticDispatch"])

def sso_runtime(folder,start):
    # Isolated Python (-I) excludes the trusted sibling modules from sys.path.
    sys.path.insert(0,str(Path(__file__).resolve().parent))
    import local_keycloak as kc
    seed=kc.read_seed()
    require(kc.owned(seed),"Local Keycloak must be running")
    token=kc.login(seed,"operator")
    prior=os.environ.get(OP)
    try:
        os.environ[OP]=token
        runtime(folder,start)
    finally:
        if prior is None:
            os.environ.pop(OP,None)
        else:
            os.environ[OP]=prior


if __name__=="__main__":
    try:
        mode,directory,key,source,*options=sys.argv[1:]
        require(not options or (options==["--local-sso"] and mode in ("passport","start")),"Invalid options")
        require(re.fullmatch("[A-Z][A-Z0-9]{2,7}",key),"Invalid project key")
        folder=Path(directory)
        if mode in ("prepare","preview"):
            prepare(folder,key,Path(source),mode=="preview")
        else:
            require(mode in ("passport","start") and read(folder/"run.json")["key"]==key,"Unexpected command")
            (sso_runtime if options else runtime)(folder,mode=="start")
    except RuntimeError as error:
        print("ERROR:",error)
        sys.exit(1)
    except Exception as error:
        print("Unexpected response or local file:",type(error).__name__,"(details suppressed)")
        sys.exit(1)
