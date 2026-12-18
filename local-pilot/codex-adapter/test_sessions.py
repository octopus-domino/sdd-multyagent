import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid

import adapter
import direct


def packet(parent="-", ticket="a", scope="b", task="c"):
    header = " ".join(("SDD-SESSION/1",scope*64,task*64,parent*64 if parent!="-" else "-",ticket*64,"code","developer"))
    return {"model":adapter.PROFILE,"messages":[
        {"role":"system","content":adapter.ARTIFACT_MARKER+header+"\n"+"rule "*300},
        {"role":"user","content":"current feedback and required objects"}]}


class Sessions(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        env = patch.dict(os.environ, {"LOCALAPPDATA":temp.name,"CODEX_HOME":temp.name,"SDD_AUTHOR_SESSIONS":"1",
            "SDD_DIRECT_MODEL":"local","SDD_DIRECT_PORT":"11434","SDD_DIRECT_SHA256":"e"*64})
        env.start()
        self.addCleanup(env.stop)
        self.thread = str(uuid.uuid4())
        self.transcript = self.root / "sessions/2026/12/18" / ("rollout-stamp-"+self.thread+".jsonl")
        self.transcript.parent.mkdir(parents=True)
        self.transcript.write_bytes(b'{"type":"session_meta"}\n')

    def turn(self, value, backend="p"):
        return adapter.AuthorSession(value, adapter.artifact_session(value), backend, {})

    def test_isolation_consumption_and_failure(self):
        session = self.turn(packet())
        session.complete({"input_tokens":10}, "result", self.thread)
        self.assertEqual(self.turn(packet("a","d",scope="f")).mode,"fallback")
        self.assertEqual(self.turn(packet("a","d"),"other").mode,"fallback")
        self.assertEqual(self.turn(packet("a","d",task="e")).mode,"review")
        self.assertEqual(self.turn(packet("a","d")).mode,"fallback")
        self.assertNotIn(self.thread,json.dumps(adapter.session_report()))

    def test_missing_expired_and_compacted(self):
        for ticket,reason in zip("abc",("expired","compact","missing")):
            session = self.turn(packet(ticket=ticket))
            session.complete({"input_tokens":196608 if reason=="compact" else 10},"result",self.thread)
            if reason=="expired":
                with adapter.closing(adapter.session_db()) as db, db:
                    db.execute("UPDATE continuation SET expires=0")
            if reason=="missing":
                self.transcript.unlink()
            value = packet(ticket,"d")
            self.assertEqual(self.turn(value).mode, "compact" if reason=="compact" else "fallback")
            self.assertEqual(value["messages"][0]["content"],"rule "*300)

    def test_cli_process_roundtrip(self):
        cli = self.root / "fake_cli.py"
        cli.write_text("""
import sys,json,pathlib
args=sys.argv
assert '--ephemeral' not in args and '--last' not in args
data=sys.stdin.buffer.read()
assert b'SDD-SESSION/' not in data and b'current feedback' in data
thread='"""+self.thread+"""'
if 'resume' in args:
    assert args[-3:]==['resume',thread,'-'] and b'rule rule' not in data
else:
    assert b'rule rule' in data
pathlib.Path(args[args.index('--output-last-message')+1]).write_bytes(b'OK')
for event in [{'type':'thread.started','thread_id':thread},{'type':'turn.started'},
              {'type':'item.completed','item':{'type':'agent_message','text':'OK'}},
              {'type':'turn.completed','usage':{'input_tokens':100,'cached_input_tokens':80,'output_tokens':5}}]:
    print(json.dumps(event))
""",encoding="utf-8")
        for value, expected in [(packet(),"fresh"),(packet("a","d"),"resume")]:
            stats={}
            adapter.run([sys.executable,str(cli)],value,diagnostics=stats)
            self.assertEqual(stats["session"],expected)
            self.assertNotIn(self.thread,str(stats))
        self.assertEqual(adapter.session_report()[1]["avg_uncached"],20)
        self.assertIn("--ephemeral",adapter.arguments(["codex"],"out"))

    def test_direct_and_opt_out(self):
        seen=[]
        def send(port,path,payload,token,until):
            seen.append(payload["messages"])
            return {"model":"local","choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"previous"}}],
                    "usage":{"prompt_tokens":23,"completion_tokens":4}}
        direct.run(packet(),{},send)
        direct.run(packet("a","d"),{},send)
        self.assertEqual(seen[-1][-2]["content"],"previous")
        self.assertEqual(seen[-1][-1]["content"],"current feedback and required objects")
        os.environ["SDD_AUTHOR_SESSIONS"]="0"
        direct.run(packet("d","e"),{},send)
        self.assertEqual(len(seen[-1]),2)
        self.assertNotIn("previous",json.dumps(adapter.session_report()))

    def test_long_cached_chain_and_cost_pressure(self):
        parent = "-"
        for n in range(10):
            ticket = format(n,"x")
            turn = self.turn(packet(parent,ticket))
            self.assertEqual(turn.mode,"fresh" if n==0 else "resume")
            turn.complete({"input_tokens":80000,"cached_input_tokens":78000},"{}",self.thread)
            parent = ticket
        for ticket in "abc":
            turn = self.turn(packet(parent,ticket))
            self.assertEqual(turn.mode,"resume")
            turn.complete({"input_tokens":48000,"cached_input_tokens":0},"{}",self.thread)
            parent = ticket
        self.assertEqual(self.turn(packet(parent,"d")).mode,"compact")

    def test_verified_error_release_and_dirty_fallback(self):
        first=self.turn(packet())
        first.pages=["b"*64]
        first.complete({"input_tokens":300},'{"files":{"A.java":"private body"}}',self.thread)
        attempt=self.turn(packet("a","b"))
        self.assertEqual(attempt.pages,["b"*64])
        self.assertEqual(self.turn(packet("a","f")).mode,"fallback")
        attempt.release_unchanged()
        retry=self.turn(packet("a","c"))
        self.assertEqual(retry.mode,"resume")
        self.transcript.write_bytes(b'{"rejected":true}\n')
        retry.release_unchanged()
        current=packet("a","d")
        restored=self.turn(current)
        self.assertEqual(restored.mode,"fallback")
        self.assertEqual(restored.pages,[])
        self.assertIn("A.java",str(current))
        self.assertNotIn("private body",str(current))
        self.assertNotIn("rejected",str(current))
        self.assertIn("current feedback",str(current))

    def test_partial_instruction_and_protected_limit(self):
        prefix="shared\n"*280
        def rules(value,end):
            first=value["messages"][0]
            first["content"]=first["content"].replace("rule "*300,prefix+end)
            return value
        self.turn(rules(packet(),"old")).complete({"input_tokens":2000},"{}",self.thread)
        value=rules(packet("a","b"),"new\nЛимит MCP 4.")
        second=self.turn(value)
        self.assertGreater(second.omitted,1024)
        self.assertNotIn("shared",str(value))
        self.assertIn("new",str(value))
        self.assertEqual(second.tool_limit[1],"4")
        second.complete({"input_tokens":3000},"{}",self.thread)
        value=rules(packet("b","c"),"new\nЛимит MCP 4.")
        self.turn(value)
        self.assertIn("new",str(value))
        self.assertIn("Лимит MCP 4.",str(value))

    def test_role_isolation_and_changed_file(self):
        first=self.turn(packet())
        first.complete({"input_tokens":100},"{}",self.thread)
        other=packet("a","b")
        other["messages"][0]["content"]=other["messages"][0]["content"].replace("developer","qa")
        self.assertEqual(self.turn(other).mode,"fallback")
        self.transcript.write_bytes(b'{"type":"unexpected"}\n')
        self.assertEqual(self.turn(packet("a","c")).mode,"fallback")

    def test_migration_of_prior_statistics(self):
        with adapter.closing(adapter.session_db()) as db,db:
            db.execute("DROP TABLE samples")
            db.execute("CREATE TABLE samples(ts,stage,role,engine,mode,input,cached,output,omitted_bytes)")
            db.execute("INSERT INTO samples VALUES(?,?,?,?,?,?,?,?,?)",(int(adapter.time.time()),"code","developer","codex","fresh",100,5,20,0))
        report=adapter.session_report()[0]
        self.assertEqual(report["avg_uncached"],95)
        self.assertEqual(report["page_hits"],0)

    def test_local_reuses_references_without_payload_and_can_retry(self):
        def local(value):
            return adapter.AuthorSession(value,adapter.artifact_session(value),"local",{},local=True)
        local(packet()).complete({"input_tokens":200},'{"files":{"A.java":"private payload"}}')
        for ticket in "bc":
            turn=local(packet("a",ticket))
            self.assertEqual(turn.mode,"resume")
            self.assertIn("A.java",turn.memory)
            self.assertNotIn("private payload",turn.memory)

    def test_compacted_history_cannot_suppress_current_instructions(self):
        self.transcript.write_bytes(b'{"type":"compacted","payload":{}}\n')
        turn=self.turn(packet())
        turn.pages=["a"*64]
        turn.complete({"input_tokens":5000,"cached_input_tokens":4200,"output_tokens":5},"{}",self.thread)
        current=packet("a","d")
        retry=self.turn(current)
        self.assertEqual(retry.mode,"fallback")
        self.assertEqual(retry.pages,[])
        self.assertIn("rule rule",str(current))
        self.assertEqual(adapter.session_report()[0]["cache_percent"],84)

    def test_confirmed_cli_exit_without_write_preserves_native_parent(self):
        cli=self.root/"failure.py"
        cli.write_text("import sys\nassert 'resume' in sys.argv\nsys.exit(1)\n",encoding="utf-8")
        backend=[adapter.CLI_VERSION,None]
        self.turn(packet(),backend).complete({"input_tokens":10},"{}",self.thread)
        stats={}
        with self.assertRaises(adapter.Rejected):
            adapter.run([sys.executable,str(cli)],packet("a","b"),diagnostics=stats)
        self.assertTrue(stats.get("threadRestored"))
        self.assertEqual(self.turn(packet("a","d"),backend).mode,"resume")
