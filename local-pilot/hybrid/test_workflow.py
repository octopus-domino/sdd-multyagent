import json
from pathlib import Path
import tempfile
import unittest

import bridge as b
from workspace import create, submit


class Workflow(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.source = self.root / "source"
        self.work = self.root / "work"
        self.source.mkdir()
        b.git(self.source, "init", "-q", "-b", "main")
        (self.source/"README").write_bytes(b"baseline")
        self.commit(self.source)
        self.task = dict(challenge="1"*64, stage="code", inputSha256="2"*64,
                         artifact=json.dumps(dict(stepId="code", files={"src/App.java":"initial"})))
        self.pin = b.prepare(self.task, self.source, "refs/heads/main")

    def commit(self, repo):
        b.git(repo,"add","-A")
        b.git(repo,"-c","user.name=Owner","-c","user.email=test@example.invalid",
              "-c","commit.gpgsign=false","commit","-qm","test")

    def export(self):
        return create(self.task,self.pin,self.source,self.work)

    def test_roundtrip(self):
        self.export()
        self.assertEqual((self.work/"src/App.java").read_bytes(),b"initial")
        self.assertFalse((self.work/"ticket.json").exists())
        (self.work/"src/App.java").write_text("правка",encoding="utf-8")
        with self.assertRaisesRegex(ValueError,"commit"):
            submit(self.task,self.pin,self.source,self.work)
        self.commit(self.work)
        reply = submit(self.task,self.pin,self.source,self.work)
        self.assertEqual(reply,submit(self.task,self.pin,self.source,self.work))
        row=b.candidate(self.task,self.pin,self.source,reply["review"],"artifact.json")
        self.assertEqual(json.loads(row["artifact"])["files"]["src/App.java"],"правка")
        self.assertEqual(self.pin,b.prepare(self.task,self.source,self.pin["target"]))
        self.assertEqual(b.git(self.source,"status","--porcelain"),b"")

    def test_foreign_change_blocked(self):
        self.export()
        (self.work/"README").write_bytes(b"outside")
        self.commit(self.work)
        with self.assertRaisesRegex(ValueError,"unrelated"):
            submit(self.task,self.pin,self.source,self.work)
        self.assertFalse(b.git(self.source,"for-each-ref","refs/heads/review"))

    def test_stale(self):
        self.export()
        self.commit(self.work)
        (self.source/"README").write_bytes(b"new")
        self.commit(self.source)
        with self.assertRaisesRegex(ValueError,"stale"):
            submit(self.task,self.pin,self.source,self.work)

    def test_invalid_export(self):
        for path in ["../other","C:/temp",".Git/config","AUX.txt","artifact.JSON",".github/workflows/test.yml"]:
            doc=json.dumps(dict(stepId="code",files={path:"unsafe"}))
            task=dict(self.task,artifact=doc)
            pin=b.prepare(task,self.source,self.pin["target"])
            with self.assertRaises(ValueError):
                create(task,pin,self.source,self.work)
            self.assertFalse(self.work.exists())

    def test_link_in_base(self):
        obj = b.git(self.source,"hash-object","-w","README").decode().strip()
        b.git(self.source,"update-index","--add","--cacheinfo","120000,"+obj+",src")
        b.git(self.source,"-c","user.name=Owner","-c","user.email=test@example.invalid",
              "-c","commit.gpgsign=false","commit","-qm","link")
        self.pin=b.prepare(self.task,self.source,self.pin["target"])
        with self.assertRaisesRegex(ValueError,"link"):
            self.export()


    def test_revision_requires_complete_current_approval(self):
        import base64, subprocess
        import revisions as rev
        keys={}
        for owner in ["developer","qa"]:
            key=self.root/owner
            subprocess.run(["openssl","genpkey","-algorithm","Ed25519","-out",str(key)],check=True)
            keys[owner]=base64.b64encode(subprocess.check_output(
                ["openssl","pkey","-in",str(key),"-pubout","-outform","DER"])).decode()
        config=dict(repositories={"app":dict(branch=self.pin["target"],url=str(self.source),base=self.pin["base"])},
            graph=dict(owners={"app/README":["code"]},depends={"code":[],"tests":["code"]}),
            publicKeys=keys,documents={
                "code":dict(owner="developer",artifact=dict(stepId="code",files={"doc":"baseline"}),sources={"doc":"app/README"}),
                "tests":dict(owner="qa",artifact=dict(stepId="tests",files={}))})
        (self.source/"README").write_bytes(b"edited")
        self.commit(self.source)
        batch=rev.propose(config)
        self.assertEqual(batch["documents"]["tests"]["reviewDependencies"],["code"])
        self.assertEqual(batch["documents"]["code"]["artifact"]["files"]["doc"],"edited")
        approvals=[rev.approve(batch,owner,self.root/owner) for owner in keys]
        with self.assertRaisesRegex(ValueError,"missing"):
            rev.release(config,batch,approvals[:1])
        new=rev.release(config,batch,approvals)
        self.assertEqual(config["repositories"]["app"]["base"],self.pin["base"])
        self.assertEqual(new["repositories"]["app"]["base"],b.branch(self.source,self.pin["target"]))
        with self.assertRaises(subprocess.CalledProcessError):
            rev.release(config,batch,[approvals[0],rev.approve(batch,"qa",self.root/"developer")])
        (self.source/"README").write_bytes(b"changed again")
        self.commit(self.source)
        with self.assertRaisesRegex(ValueError,"stale"):
            rev.release(config,batch,approvals)

    def test_benchmark(self):
        import benchmark
        case=dict(base="a"*40,checksSha256="b"*64,case="C1",stages=["api"],checks=["schema"])
        def run(req):
            ok=req["trial"]==0
            return dict(req,checks={"schema":ok},accepted=ok,
                        stages=[dict(stage="api",tokens=10,calls=1,unknown=int(req["model"]=="missing"))])
        report=benchmark.measure(case,["complete","missing"],2,run)
        self.assertEqual(report["summary"]["complete"]["tokensPerAccepted"],20)
        self.assertEqual(report["summary"]["complete"]["successRate"],.5)
        self.assertIsNone(report["summary"]["missing"]["totalTokens"])
        with self.assertRaises(ValueError):
            benchmark.measure(case,["a","b"],2,lambda req:dict(run(req),base="c"*40))

    def test_sandbox_options(self):
        from sandbox_review import command
        cmd=command("/usr/bin/podman","sha256:"+"a"*64,"test",20)
        for option in ["--pull=never","--network=none","--read-only","--cap-drop=ALL","--security-opt=no-new-privileges"]:
            self.assertIn(option,cmd)
        with self.assertRaises(ValueError):
            command("podman","latest","test",30)


if __name__=="__main__":
    unittest.main()
