import base64
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import bridge as b
from acp_review import review


HERE = Path(__file__).resolve().parent
PROOF = HERE.parents[1] / "platform/orchestrator/src/main/java/org/sdd/orchestrator/bpmn/HandoffProof.java"


class Controls(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.git("init", "-q", "-b", "main")
        self.git("config", "user.name", "Operator")
        self.git("config", "user.email", "test@example.invalid")
        self.git("config", "commit.gpgsign", "false")
        self.git("config", "core.autocrlf", "false")
        doc = json.dumps(dict(stepId="code", files={"Demo.java":"old"}))
        self.task = dict(challenge="a"*64, stage="code", artifact=doc, inputSha256="b"*64)
        self.file = self.repo / "Demo.java"
        (self.repo / "artifact.json").write_text(doc)
        self.commit("baseline")
        self.pin = b.prepare(self.task, self.repo, "refs/heads/main")
        self.git("checkout", "-qb", "work")
        self.commit("ручная правка")

    def git(self, *args):
        return b.git(self.repo, *args).decode().strip()

    def commit(self, text):
        self.file.write_text(text, encoding="utf-8")
        self.git("add", ".")
        self.git("commit", "-qm", "test")

    def inspect(self):
        return b.candidate(self.task, self.pin, self.repo, "refs/heads/work", "artifact.json")

    def test_java_verifies_only_exact_result(self):
        row = self.inspect()
        self.assertEqual(json.loads(row["artifact"])["files"]["Demo.java"], "ручная правка")
        key = self.root / "key"
        subprocess.run(["openssl", "genpkey", "-algorithm", "Ed25519", "-out", str(key)], check=True)
        public = subprocess.check_output(["openssl", "pkey", "-in", str(key), "-pubout", "-outform", "DER"])
        ci = {k:row[k] for k in ("base","head","challenge","artifactSha256")}
        for invalid in [dict(ci,status="FAIL"), dict(ci,status="PASS",head="d"*40)]:
            with self.assertRaises(ValueError):
                b.attest(row, invalid, key)
        signed = b.attest(row, dict(ci,status="PASS"), key)
        subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-encoding", "UTF-8",
                        "-d", str(self.root), str(PROOF), str(HERE / "ProofProbe.java")], check=True)
        subprocess.run(["java", "-cp", str(self.root), "org.sdd.orchestrator.bpmn.ProofProbe",
                        base64.b64encode(public).decode(), *(str(signed[k]) for k in
                        ("challenge","base","head","artifact","issued","signature"))], check=True)

    def test_external_approval(self):
        import external
        row=self.inspect()
        keys=[]
        for name in ("ci","external"):
            key=self.root/name
            subprocess.run(["openssl","genpkey","-algorithm","Ed25519","-out",str(key)],check=True)
            der=subprocess.check_output(["openssl","pkey","-in",str(key),"-pubout","-outform","DER"])
            keys.append(base64.b64encode(der).decode())
        decision=external.endorse(row,"ARCH-123",row["artifactSha256"],key)
        with self.assertRaises(ValueError):
            external.attach(dict(row,head="a"*40),decision)
        data=external.attach(row,decision)
        subprocess.run(["java","-m","jdk.compiler/com.sun.tools.javac.Main","-encoding","UTF-8",
                        "-d",str(self.root),str(PROOF),str(HERE/"ExternalProbe.java")],check=True)
        subprocess.run(["java","-cp",str(self.root),"org.sdd.orchestrator.bpmn.ExternalProbe",
                        *keys,*(str(data[k]) for k in ("challenge","base","head","artifact","externalRef",
                        "externalIssued","externalSignature"))],check=True)

    def test_target_changed(self):
        self.git("checkout","-q","main")
        self.commit("external")
        with self.assertRaisesRegex(ValueError, "target moved"):
            self.inspect()

    def test_wrong_ticket(self):
        self.task["challenge"] = "d"*64
        with self.assertRaises(ValueError):
            self.inspect()

    def test_unknown_files_and_cycles(self):
        graph = dict(owners={"Demo.java":["a"]}, depends={"a":["b"],"b":["a"],"c":[]})
        self.assertEqual(b.impact(self.inspect()["paths"], graph)["affected"], ["a","b"])
        self.assertTrue(b.impact(["new"], graph)["fullReview"])
        self.assertEqual(b.impact(["new"], graph)["affected"], ["a","b","c"])

    def test_benchmark(self):
        a = dict(base="c"*40, checksSha256="b"*64, case="case", model="m", accepted=True,
                 stages=[dict(stage="api", tokens=170, calls=2, unknown=0)])
        self.assertEqual(b.compare(a,a)["deltaTokens"], 0)
        for override in [dict(model="other"),dict(accepted=False),dict(stages=[])]:
            with self.assertRaises(ValueError):
                b.compare(a,dict(a,**override))

    def test_scm_poll(self):
        from sync import collect
        spec = dict(url=str(self.repo),branch="refs/heads/work",base=self.pin["base"])
        config = dict(repositories={"java":spec},
                      graph=dict(owners={"java/Demo.java":["class"]},depends={"class":[],"test":["class"]}))
        report = collect(config)
        self.assertEqual(report["status"],"REVIEW_REQUIRED")
        self.assertEqual(report["affected"],["class","test"])
        spec["base"] = report["heads"]["java"]
        self.assertEqual(collect(config)["status"],"UNCHANGED")

    def test_acp(self):
        agent = self.root / "fake.py"
        agent.write_text("""
import sys, json
def send(**msg): print(json.dumps(dict(msg,jsonrpc="2.0")),flush=True)
for i in [1,2,3]:
    req=json.loads(input())
    assert req['id']==i
    if i==1: send(id=i,result={"protocolVersion":1})
    if i==2: send(id=i,result={"sessionId":"local"})
    if i==3:
        send(id=12,method="session/request_permission",params={})
        assert json.loads(input())["result"]["outcome"]["outcome"]=="cancelled"
        send(method="session/update",params={"sessionId":"local","update":{
          "sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"review"}}})
        send(id=i,result={"stopReason":"end_turn"})
""")
        self.assertEqual(review([sys.executable,str(agent)],self.task,10)["comments"], "review")


if __name__ == "__main__":
    unittest.main()
