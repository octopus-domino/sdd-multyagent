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
        self.transcript.touch()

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
        for reason in ("expired","compact","missing"):
            session = self.turn(packet())
            session.complete({"input_tokens":48000 if reason=="compact" else 10},"result",self.thread)
            if reason=="expired":
                with adapter.closing(adapter.session_db()) as db, db:
                    db.execute("UPDATE continuation SET expires=0")
            if reason=="missing":
                self.transcript.unlink()
            value = packet("a","d")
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
