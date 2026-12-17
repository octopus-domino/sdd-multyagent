import tempfile
import unittest
from pathlib import Path
import adapter


class Limits(unittest.TestCase):
    def test_expanded_input(self):
        message = {"role": "user", "content": "я" * 80000}
        body = {"model": adapter.PROFILE, "messages": [message], "max_tokens": 8192}
        self.assertIn(b"16000", adapter.prompt(body))
        message["content"] *= 2
        with self.assertRaisesRegex(adapter.Rejected, "input-limit"):
            adapter.prompt(body)

    def test_answer_budget_and_distinct_causes(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "answer"
            target.write_text("я" * 16000 + "\n", encoding="utf-8")
            self.assertEqual(len(adapter.read_answer(target)), 16000)
            for raw, code in [(b"", "empty"), (b"\xff", "invalid-utf8"),
                              (b"x" * 16001, "too-long"), (("😀" * 8001).encode(), "too-long"),
                              (b"-----BEGIN PRIVATE KEY-----", "key-material")]:
                target.write_bytes(raw)
                with self.assertRaisesRegex(adapter.Rejected, "codex-answer-" + code):
                    adapter.read_answer(target)


class MemoryAccess(unittest.TestCase):
    def test_only_scoped_mcp_is_allowed(self):
        import json
        def events(server, name):
            return b"\n".join(json.dumps(evt).encode() for evt in [
                {"type": "item.completed", "item": {"type": "mcp_tool_call", "server": server, "tool": name}},
                {"type": "item.completed", "item": {"type": "agent_message", "text": "OK"}},
                {"type": "turn.completed", "usage": {"input_tokens": 123}}])
        raw = events("team_memory", "read_object")
        self.assertEqual(adapter.read_events(events("team_memory", "stage_objects"), "OK", True)["input_tokens"], 123)
        self.assertEqual(adapter.read_events(raw, "OK", True)["input_tokens"], 123)
        for data, enabled in [(raw, False), (events("other", "read_object"), True), (events("team_memory", "write"), True)]:
            with self.assertRaises(adapter.Rejected):
                adapter.read_events(data, "OK", enabled)

    def test_one_time_ticket_is_not_present_in_model_input(self):
        from unittest.mock import patch
        import uuid
        with tempfile.TemporaryDirectory() as folder, patch.object(Path, "home", return_value=Path(folder)):
            ticket = str(uuid.uuid4())
            token = "a"*64
            path = Path(folder)/(".sdd-memory-"+ticket)
            path.write_text("34562 "+token, encoding="ascii")
            message = {"role": "system", "content": "SDD-MCP/1 "+ticket+"\nreview"}
            body = {"model": adapter.PROFILE, "messages": [message]}
            env = {}
            port = adapter.memory_session(body, env)
            self.assertFalse(path.exists())
            self.assertEqual(env["SDD_MEMORY_SESSION"], token)
            self.assertEqual(port, 34562)
            prompt = adapter.prompt(body, True)
            self.assertNotIn(ticket.encode(), prompt)
            self.assertNotIn(token.encode(), prompt)
            self.assertNotIn(token, " ".join(adapter.arguments(["codex"], path, None, port)))
            self.assertIn(b"team_memory", prompt)

class DeadlineTest(unittest.TestCase):
    def test_strip_policy_before_memory_session_and_reject_invalid(self):
        message = {"role": "system", "content": "SDD-TIME/1 600 300 " + "a"*64 + "\nSDD-MCP/1 ticket"}
        self.assertEqual(adapter.time_limits({"messages":[message]}, 120), (600,300))
        self.assertEqual(message["content"], "SDD-MCP/1 ticket")
        message["content"] = "SDD-TIME/1 300 600 " + "a"*64 + "\ntext"
        with self.assertRaises(adapter.Rejected):
            adapter.time_limits({"messages":[message]}, 120)

    def test_idle_extension_and_absolute_stop(self):
        with tempfile.TemporaryDirectory() as folder:
            f = Path(folder)/"events"
            progress = b'{"type":"item.completed","item":{"type":"mcp_tool_call","server":"team_memory"}}\n'
            d = adapter.Deadline(0,600,240)
            f.write_bytes(progress)
            d.check(220,f)
            d.check(300,f)
            f.write_bytes(progress+b'{"type":"error"}\n')
            with self.assertRaisesRegex(adapter.Rejected,"codex-idle-timeout"):
                d.check(460,f)
            d = adapter.Deadline(0,600,300)
            for i in range(1,4):
                f.write_bytes(progress*i)
                d.check(195*i,f)
            with self.assertRaisesRegex(adapter.Rejected,"codex-timeout"):
                d.check(600,f)


class Reconnect(unittest.TestCase):
    start = b'{"type":"turn.started"}'
    retry = b'{"type":"error","message":"Reconnecting... 1/5 (stream disconnected before completion: stream closed before response.completed)"}'
    answer = b'{"type":"item.completed","item":{"type":"agent_message","text":"OK"}}'
    end = b'{"type":"turn.completed","usage":{"input_tokens":42}}'

    def test_recovered_stream(self):
        raw = b"\n".join([self.start, self.retry, self.retry.replace(b"1/5", b"2/5"), self.answer, self.end])
        self.assertEqual(adapter.read_events(raw, "OK"), {"input_tokens": 42})
        with self.assertRaises(adapter.Rejected):
            adapter.read_events(raw, "different")

    def test_fail_closed(self):
        for event in (b'{"type":"error","message":"fatal"}', b'{"type":"turn.failed"}',
                      b'{"type":"unknown"}', self.retry.replace(b"1/5", b"6/5"),
                      b'{"type":"item.completed","item":{"type":"command_execution"}}'):
            with self.subTest(event=event), self.assertRaises(adapter.Rejected):
                adapter.read_events(b"\n".join([self.start, self.retry, event, self.answer, self.end]), "OK", True)
        for events in ([self.start, self.answer, self.retry, self.end],
                       [self.start, self.retry, self.answer], [self.retry, self.answer, self.end],
                       [self.start, self.answer, self.end, self.retry],
                       [self.start, self.answer, self.end, self.end]):
            with self.assertRaises(adapter.Rejected):
                adapter.read_events(b"\n".join(events), "OK")

class RecoveryDiagnostics(unittest.TestCase):
    def test_exit_is_redacted_and_ignores_model_text(self):
        with tempfile.TemporaryDirectory() as folder:
            errors, events = Path(folder)/"err", Path(folder)/"events"
            events.write_text('{"type":"item.completed","item":{"text":"usage limit SECRET"}}')
            for msg, category in [("401 Unauthorized","auth"),("ENOSPC","disk"),("stream disconnected","network"),
                                  ("usage limit","quota"),("429 Too Many Requests","rate"),("other","unknown")]:
                errors.write_text(msg + " SECRET")
                self.assertEqual(adapter.exit_diagnostic(-2, errors, events),"codex-exit-"+category+"-n2")
            events.write_text('{"type":"turn.failed","error":{"message":"context_length_exceeded SECRET"}}')
            self.assertEqual(adapter.exit_diagnostic(1, errors, events),"codex-exit-context-1")

    def test_probe_never_infers(self):
        from unittest.mock import patch
        import subprocess
        version = subprocess.CompletedProcess([],0,adapter.CLI_VERSION.encode(),b"warning on stderr")
        login = subprocess.CompletedProcess([],0,b"",b"Logged in using ChatGPT")
        with patch.object(adapter.subprocess,"run",side_effect=[version,login]) as run:
            self.assertTrue(adapter.readiness(["codex"])["available"])
            self.assertEqual([x.args[0] for x in run.call_args_list],[["codex","--version"],["codex","login","status"]])
        with patch.object(adapter.subprocess,"run",side_effect=[version,version]):
            self.assertEqual(adapter.readiness(["codex"])["reason"],"login")
        with patch.object(adapter.subprocess,"run",side_effect=subprocess.TimeoutExpired("X",3)):
            self.assertEqual(adapter.readiness(["codex"])["reason"],"timeout")


class ArtifactTransport(unittest.TestCase):
    def test_artifact_session_only_after_system_controls(self):
        value = {"messages": [{"role": "system", "content": "SDD-TIME/1 600 300 " + "a"*64 + "\n" +
                               adapter.ARTIFACT_MARKER + "task"}]}
        self.assertEqual(adapter.time_limits(value, 120), (600, 300))
        self.assertIsNone(adapter.memory_session(value, {}))
        self.assertTrue(adapter.artifact_session(value))
        self.assertEqual(value["messages"][0]["content"], "task")
        for role, prefix in [("user", ""), ("assistant", ""), ("system", "data\n")]:
            self.assertFalse(adapter.artifact_session({"messages": [
                {"role": role, "content": prefix + adapter.ARTIFACT_MARKER + "task"}]}))

    def test_utf16_boundary_and_rejection_without_truncation(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "answer"
            text = "😀" * 32000
            target.write_bytes(text.encode())
            self.assertEqual(adapter.read_answer(target, True), text)
            target.write_bytes((text+"x").encode())
            with self.assertRaisesRegex(adapter.Rejected, "codex-answer-too-long"):
                adapter.read_answer(target, True)

    def test_cli_round_trip_and_default_reviewer_limit(self):
        import sys
        with tempfile.TemporaryDirectory() as folder:
            cli = Path(folder) / "reply.py"
            cli.write_text("""
import sys, json, pathlib
assert b'SDD-ARTIFACT/1' not in sys.stdin.buffer.read()
answer = json.dumps({'files': {'main.js': 'a'*24000}, 'done': True})
pathlib.Path(sys.argv[sys.argv.index('--output-last-message')+1]).write_bytes(answer.encode())
print(json.dumps({'type':'turn.started'}))
print(json.dumps({'type':'item.completed','item':{'type':'agent_message','text':answer}}))
print(json.dumps({'type':'turn.completed','usage':{'output_tokens':1234}}))
""", encoding="utf-8")
            def attempt(marker):
                return adapter.run([sys.executable, str(cli)], {"model": adapter.PROFILE,
                    "messages": [{"role": "system", "content": marker+"task"}]})
            answer, usage = attempt(adapter.ARTIFACT_MARKER)
            self.assertEqual(adapter.json.loads(answer)["files"]["main.js"], "a"*24000)
            self.assertEqual(usage["output_tokens"], 1234)
            with self.assertRaisesRegex(adapter.Rejected, "codex-answer-too-long"):
                attempt("")

class Diagnostics(unittest.TestCase):
    def test_only_safe_counters(self):
        raw = b"""{"type":"turn.started"}
{"type":"item.completed","item":{"type":"mcp_tool_call","server":"team_memory","tool":"read_object","arguments":"private"}}
{"type":"item.completed","item":{"type":"reasoning","text":"private"}}
{"type":"item.completed","item":{"type":"agent_message","text":"private"}}
{"type":"turn.completed","usage":{"input_tokens":10,"reasoning_output_tokens":3}}"""
        stats = {}
        self.assertEqual(adapter.read_events(raw, "private", True, stats), {"input_tokens": 10})
        self.assertNotIn("private", str(stats))
        self.assertEqual(stats["tools"], {"read_object": 1})
        self.assertEqual(stats["reasoningTokens"], 3)
        self.assertEqual(stats["messages"], 1)

class SnapshotTransport(unittest.TestCase):
    def test_exact_checkout_fingerprints(self):
        import hashlib
        import json
        root = Path(__file__).resolve().parents[2]
        resource = root / "platform/orchestrator/src/main/resources/practice/snapshot-transport.json"
        approved = json.loads(resource.read_text(encoding="utf-8"))
        for key, path in (("adapter", "local-pilot/codex-adapter/adapter.py"),
                          ("gateway", "local-pilot/codex-adapter/gateway.yml"),
                          ("direct", "local-pilot/codex-adapter/direct.py"),
                          ("protocol", "platform/execution/protocol.py")):
            with self.subTest(component=key):
                raw = (root / path).read_bytes()
                lf = raw.replace(b"\r\n", b"\n")
                expected = [hashlib.sha256(data).hexdigest().upper()
                            for data in (lf, lf.replace(b"\n", b"\r\n"))]
                self.assertEqual(approved[key], expected)
                self.assertIn(hashlib.sha256(raw).hexdigest().upper(), expected)
