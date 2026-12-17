import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree
import calculator_run as c


class CalculatorRun(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder=Path(tmp.name)
        self.source=self.folder/"prior.json"
        self.cfg=c.read(Path(__file__).with_name("product-manifest.example.json"))
        self.cfg.update(teamId="team",projectId="prior")
        self.cfg["kaneo"].update(teamId="team",projectId="prior",assignees={"analyst":"user"})
        self.git=self.cfg["github"]
        self.git.update(repository=c.REPO,repositoryId=1492867049,baseSha="a"*40,acceptance="SINGLE_OPERATOR_PILOT",allowPublicSynthetic=True)
        c.save(self.source,self.cfg)
        self.projects=[]
        self.tasks=[]
        self.passports=[]
        self.root=None
        self.child_version=0
        self.instances=[]
        self.tree=[]
        self.calls=[]
        self.api=patch.object(c,"api",self.request)
        self.api.start()
        self.addCleanup(self.api.stop)

    def request(self,key,path,body=None):
        self.calls.append((key,path,body))
        if key==c.GIT:
            self.assertIsNone(body)
            if path=="":return dict(id=1492867049,full_name=c.REPO,archived=False,permissions={"push":True})
            if path=="/git/ref/heads/main":return {"object":{"sha":"a"*40}}
            if path.startswith("/git/trees/"):return dict(truncated=False,tree=self.tree)
        if path=="project/prior":return dict(id="prior",workspaceId="team")
        if path=="project?workspaceId=team":return self.projects
        if key==c.WRITE and path=="project":
            self.projects.append(dict(body,id="new"))
            return self.projects[-1]
        if path=="task/tasks/new?page=1&limit=30":
            cols=[dict(slug=s,isFinal=s=="done",tasks=self.tasks if s=="to-do" else []) for s in ["to-do","in-progress","done"]]
            return dict(data=dict(columns=cols,plannedTasks=[],id="new",workspaceId="team"),pagination=dict(totalPages=1))
        if key==c.WRITE and path=="task/new":
            self.tasks.append(dict(body,id="story",workspaceId="team",projectId="new"))
            return self.tasks[0]
        if path=="task/story":return self.tasks[0]
        self.assertEqual(key,c.OP)
        state=c.read(self.folder/"run.json")
        draft=state["draft"]
        if path=="team/clone":
            xml=(Path(c.__file__).resolve().parents[2]/"architecture/bpmn"/(body["templateId"]+".bpmn")).read_text(encoding="utf-8")
            if self.root is None:
                self.root=dict(body,version=0,xml=xml.replace("\n","\r\n"))
            return self.root.copy()
        if path=="team/drafts/"+draft:
            ElementTree.fromstring(body["xml"])
            self.assertIn("COMPACT",body["xml"])
            self.assertEqual(body["expectedVersion"],self.root["version"])
            self.root.update(name=body["name"],xml=body["xml"],version=self.root["version"]+1)
            return self.root.copy()
        route=path.removeprefix("team/runtime/")
        if route=="passports":
            default=dict(kaneo=c.read(self.folder/"product.json")["kaneo"],github=self.git,practice=dict(purpose="Calc",technology="Java",extras=[]),
                         query="calculatorpilot",models={},focus={})
            if body is None:return dict(projects=self.passports,defaults=default,profile="pilot")
            self.assertEqual(body["settings"]["projectId"],"new")
            self.passports.append(dict(id=body["id"],version=1,settings=dict(default,publicationId=body["publicationId"],memory=body["settings"].get("memory",{}))))
            return self.passports[-1]
        versions={draft:self.root["version"] if self.root else 0,"child":self.child_version}
        if route=="drafts/"+draft+"/check":return dict(ready=True,versions=versions)
        if route=="drafts/"+draft+"/publish":
            self.assertEqual(body["expectedVersion"],1)
            self.assertEqual(body["expectedVersions"],versions)
            return dict(id=body["id"],profile="pilot",draftId=draft)
        if route=="projects/new/stories?page=1":return dict(rows=self.tasks)
        if route=="instances":
            if body is None:return self.instances
            self.instances.append(dict(body,state="ACTIVE"))
        elif route!="instances/"+state["run"]:self.fail(path)
        return dict(instance=self.instances[0],automaticDispatch=True,project=dict(snapshot=dict(projectId=state["passport"])))

    def prepare(self,preview=False):
        c.prepare(self.folder,"CALC3",self.source,preview)

    def test_preview_has_no_writes(self):
        self.prepare(True)
        self.assertFalse(any(body for _,_,body in self.calls))
        self.assertEqual(list(self.folder.iterdir()),[self.source])

    def test_resume_and_repeat_start(self):
        for _ in range(2):
            self.prepare()
            c.runtime(self.folder)
        self.assertFalse(self.instances)
        for _ in range(2):
            c.runtime(self.folder,True)
        self.assertEqual([len(x) for x in (self.projects,self.tasks,self.passports,self.instances)],[1,1,1,1])
        self.assertEqual(c.read(self.source),self.cfg)

    def test_start_preserves_pre_budget_v7_passport(self):
        self.prepare()
        journal=self.folder/"run.json"
        state=c.read(journal)
        state.pop("budgetVersion")
        c.save(journal,state)
        c.runtime(self.folder)
        c.runtime(self.folder,True)
        self.assertEqual(self.passports[0]["settings"]["memory"],c.PRIOR_OBJECT_MEMORY)
        self.assertEqual(len(self.instances),1)

    def test_new_run_clones_catalog_v7_with_graph_policy(self):
        self.prepare()
        c.runtime(self.folder)
        clone=next(body for _,path,body in self.calls if path=="team/clone")
        self.assertEqual((clone["templateId"],clone["templateRevision"]),("SDD_Pilot_Focused_Overview",7))
        draft=next(body for _,path,body in self.calls if path.startswith("team/drafts/"))
        self.assertEqual(draft["name"],"Calculator CALC3 · SDLC v7")
        root=ElementTree.fromstring(draft["xml"])
        pins=[n for n in root.iter() if "knowledge.pin" in n.attrib.values()]
        self.assertEqual(len(pins),1)
        settings=json.loads(next(v for k,v in pins[0].attrib.items() if k.endswith("}settings")))
        self.assertEqual(settings["strategy"],"GRAPH")
        self.assertEqual(settings["reuse"],"true")

    def test_resume_saved_root_without_overwriting_changes(self):
        self.prepare()
        self.child_version=1
        with self.assertRaisesRegex(RuntimeError,"package changed"):
            c.runtime(self.folder)
        self.child_version=0
        saved=self.root.copy()
        for change in (dict(name="Manual"),dict(xml="<manual/>"),dict(version=2)):
            with self.subTest(change=change):
                self.root={**saved,**change}
                with self.assertRaisesRegex(RuntimeError,"Review"):
                    c.runtime(self.folder)
        self.assertFalse(any(path.endswith("/publish") for _,path,_ in self.calls))
        self.root=saved
        c.runtime(self.folder)
        self.assertEqual(sum(path.startswith("team/drafts/") for _,path,_ in self.calls),1)
        self.assertEqual(len(self.passports),1)

    def test_v6_journal_keeps_original_package(self):
        self.prepare()
        journal=self.folder/"run.json"
        state=c.read(journal)
        state["templateRevision"]=6
        c.save(journal,state)
        c.runtime(self.folder)
        clone=next(body for _,path,body in self.calls if path=="team/clone")
        self.assertEqual((clone["templateId"],clone["templateRevision"]),("SDD_Pilot_Context_Overview",6))

    def test_unversioned_preparation_keeps_its_v5_draft(self):
        self.prepare()
        journal=self.folder/"run.json"
        state=c.read(journal)
        state.pop("templateRevision")
        c.save(journal,state)
        self.prepare()
        c.runtime(self.folder)
        clone=next(body for _,path,body in self.calls if path=="team/clone")
        self.assertEqual((clone["templateId"],clone["templateRevision"]),("SDD_Pilot_Decisions_Overview",5))

    def test_fresh_calc7_uses_own_passport_and_sso_without_starting_agents(self):
        import local_keycloak as kc
        c.prepare(self.folder,"CALC7",self.source)
        with patch.object(kc,"read_seed",return_value=bytes(32)),patch.object(kc,"owned",return_value=True), \
                patch.object(kc,"login",return_value="fixture") as login,patch.dict(c.os.environ,{c.OP:"prior"}):
            c.sso_runtime(self.folder,False)
            login.assert_called_once_with(bytes(32),"operator")
            self.assertEqual(c.os.environ[c.OP],"prior")
        self.assertEqual(self.passports[0]["settings"]["memory"],c.OBJECT_MEMORY)
        self.assertEqual(self.projects[0]["slug"],"CALC7")
        self.assertFalse(self.instances)
        self.passports[0]["settings"]["memory"]={}
        with self.assertRaisesRegex(RuntimeError,"object memory"):
            c.runtime(self.folder,True)
        self.assertFalse(self.instances)

    def test_prior_journal_keeps_inherited_policy(self):
        self.prepare()
        path=self.folder/"run.json"
        state=c.read(path)
        del state["objectMemory"]
        c.save(path,state)
        c.runtime(self.folder)
        self.assertEqual(self.passports[0]["settings"]["memory"],{})

    def test_existing_name_blocks_adoption(self):
        self.projects.append(dict(name="Other",slug="CALC3"))
        with self.assertRaises(RuntimeError):self.prepare()
        self.assertFalse(self.tasks)

    def test_no_retry_after_unknown_create(self):
        self.prepare()
        self.tasks.clear()
        state=c.read(self.folder/"run.json")
        state.pop("story")
        state["posting"]=True
        c.save(self.folder/"run.json",state)
        with self.assertRaises(RuntimeError):self.prepare()
        self.assertFalse(self.tasks)

    def test_existing_sources_block_creation(self):
        self.tree.append(dict(path="openspec/changes"))
        with self.assertRaises(RuntimeError):self.prepare()
        self.assertFalse(self.projects)

    def test_changed_passport_blocks_start(self):
        self.prepare()
        c.runtime(self.folder)
        self.passports[0]["version"]=2
        with self.assertRaises(RuntimeError):c.runtime(self.folder,True)
        self.assertFalse(self.instances)

    def test_denied_story_creation_can_resume_without_second_board(self):
        def deny(key,path,body=None):
            if key==c.WRITE and path=="task/new":
                raise c.Rejected("HTTP 403")
            return self.request(key,path,body)
        with patch.object(c,"api",deny),self.assertRaises(c.Rejected):
            self.prepare()
        self.prepare()
        self.assertEqual(len(self.projects),1)
        self.assertEqual(len(self.tasks),1)
