"""Offline Windows installer contract tests. No user secrets, network or live containers."""
import json
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch, Mock

import fresh
import manifest


class InstallTest(unittest.TestCase):
    def test_manifest_binds_real_ids_and_excludes_keys(self):
        def sample(base,path,key):
            if path=="/v1/models":
                return {"data":[dict(id="reasoning",capability="CHAT",maxOutputTokens=8192,
                                     revision="v1",sha256="c"*64)]}
            if path=="workspace":
                return [dict(id="workspace1",name="Pilot")]
            if path=="project?workspaceId=workspace1":
                return [dict(id="project1",workspaceId="workspace1",name="Calculator")]
            if path=="project/project1":
                return dict(workspaceId="workspace1")
            if path=="task/tasks/project1?page=1&limit=30":
                return dict(data=dict(id="project1",workspaceId="workspace1",
                    plannedTasks=[dict(id="story",title="Calculator")],
                    columns=[dict(slug=s,isFinal=s=="done") for s in ("to-do","in-progress","done")]))
            if path=="task/story":
                return dict(userId="user1",workspaceId="workspace1",projectId="project1")
            if path=="":
                return dict(full_name=manifest.PUBLIC,id=1492867049,private=False,
                            archived=False,permissions=dict(push=True),default_branch="main")
            if path.startswith("/git/trees/"):
                return {"tree":[{"path":"README.md"}],"truncated":False}
            if path=="/branches/main":
                return dict(commit=dict(sha="e"*40))
            raise AssertionError(path)
        with patch.object(manifest,"get",side_effect=sample), patch("builtins.input",return_value=""), \
                patch.object(manifest.subprocess,"check_output",return_value="a"*40), \
                patch.dict("os.environ",{"SDD_BPMN_GITHUB_TOKEN":"sensitive"}):
            result=manifest.build(dict(sourceCommit="a"*40,javaImageId="sha256:"+"b"*64,policySha256="f"*64))
        self.assertEqual(len(result["modelPins"]),8)
        self.assertEqual(len(result["kaneo"]["assignees"]),10)
        self.assertEqual(result["kaneo"]["doneStatus"],"done")
        self.assertEqual(result["github"]["acceptance"],"SINGLE_OPERATOR_PILOT")
        self.assertNotIn("sensitive",json.dumps(result))
        self.assertNotIn("REPLACE",json.dumps(result))

    def test_reject_foreign_public_repository(self):
        with patch("builtins.input",return_value="someone/project"),patch.object(manifest,"get",return_value={"private":False}):
            with self.assertRaises(RuntimeError):
                manifest.repository()

    def test_stale_admission_rejected_before_network(self):
        with patch.object(manifest.subprocess,"check_output",return_value="a"*40),patch.object(manifest,"get") as remote:
            with self.assertRaises(RuntimeError):
                manifest.build({"sourceCommit":"b"*40})
            remote.assert_not_called()

    def test_only_exact_fresh_target_is_accepted(self):
        functions=runpy.run_path(str(fresh.PILOT/"orchestrator/prepare-db.py"))
        check=functions["check_podman_target"]
        with tempfile.TemporaryDirectory() as tmp:
            marker=Path(tmp)/"test"
            check.__globals__["FRESH"]=marker
            uid="b"*32
            record=dict(installation=uid,images={fresh.PG:"a"*64},containers={fresh.PG:"exact"})
            marker.write_text(json.dumps(record))
            state=dict(Id="exact",Image="a"*64,State=dict(Running=True),
                       Config=dict(Labels={"sdd.install":uid}),
                       Mounts=[dict(Type="volume",Name="sdd-platform-"+uid,Destination="/var/lib/postgresql/data")])
            with patch("subprocess.run",return_value=Mock(stdout=json.dumps([state]))):
                check()
            for field,value in (("Id","other"),("Image","b"*64),("Mounts",[])):
                with patch("subprocess.run",return_value=Mock(stdout=json.dumps([dict(state,**{field:value})]))):
                    with self.assertRaises(RuntimeError):
                        check()

    def test_restored_volume_is_not_adopted(self):
        with patch.object(fresh,"exists",side_effect=[False,True]),patch.object(fresh,"pod",return_value=Mock(stdout='[{"Labels":{}}]')):
            with self.assertRaisesRegex(RuntimeError,"Foreign volume"):
                fresh.ensure(dict(installation="new",containers={}),fresh.PG,[],{},"previous")
