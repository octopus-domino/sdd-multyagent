import copy
import json
import os
from pathlib import Path
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
from http.server import BaseHTTPRequestHandler, HTTPServer
import adapter
import direct
from protocol import Rejected


def result(content="ok", calls=None):
    return {"model": "local", "choices": [{"finish_reason": "tool_calls" if calls else "stop",
            "message": {"role": "assistant", "content": content, "tool_calls": calls}}],
            "usage": {"prompt_tokens": 15, "completion_tokens": 4, "prompt_tokens_details": {"cached_tokens": 5}}}


def tool(name="read_object"):
    return {"id": "call_1", "type": "function", "function": {"name": name, "arguments": '{"id":"REQ_A"}'}}


class DirectTest(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {"SDD_DIRECT_MODEL": "local", "SDD_DIRECT_SHA256": "a"*64,
                                      "SDD_DIRECT_PORT": "11434", "SDD_DIRECT_TOKEN": "local-key"})
        env.start()
        self.addCleanup(env.stop)
        self.value = next(direct.fixtures())["request"]

    def test_http_and_profile(self):
        class Local(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(handler):
                handler.send_response(200)
                handler.end_headers()
                handler.wfile.write(b'{"data":[{"id":"local"}]}')

            def do_POST(handler):
                packet = json.loads(handler.rfile.read(int(handler.headers["Content-Length"])))
                self.assertEqual(handler.path, "/v1/chat/completions")
                self.assertEqual(packet["model"], "local")
                self.assertEqual(handler.headers["Authorization"], "Bearer local-key")
                handler.send_response(200)
                handler.end_headers()
                handler.wfile.write(json.dumps(result()).encode())

        with HTTPServer(("127.0.0.1", 0), Local) as http:
            os.environ["SDD_DIRECT_PORT"] = str(http.server_port)
            worker = threading.Thread(target=http.serve_forever, daemon=True)
            worker.start()
            try:
                self.assertTrue(direct.ready())
                stats = {}
                text, usage = direct.run(self.value, stats)
                self.assertEqual(text, "ok")
                self.assertEqual(usage, {"input_tokens": 15, "output_tokens": 4, "cached_input_tokens": 5})
                self.assertNotIn("local-key", str(stats))
                pin = direct.profile()
                os.environ["SDD_DIRECT_SHA256"] = "b"*64
                self.assertNotEqual(direct.profile(), pin)
            finally:
                http.shutdown()
                worker.join()

    def test_tool_calls_are_scoped_and_metered(self):
        for mode in ("ok", "repeat", "unexpected", "over"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as root, patch.object(Path, "home", return_value=Path(root)):
                ticket = "12345678-1234-1234-1234-123456789abc"
                file = Path(root, ".sdd-memory-"+ticket)
                file.write_text("30000 "+"b"*64, encoding="ascii")
                value = copy.deepcopy(self.value)
                value["messages"][0]["content"] = "SDD-MCP/1 "+ticket+"\nrole"
                stats = {}

                def send(port, path, body, token, until):
                    if path == "/mcp":
                        self.assertEqual(token, "b"*64)
                        data = {"_meta": {"maxCalls": 1}, "tools": [{"name": "read_object", "description": "read", "inputSchema": {}}]}
                        return {"id": body["id"], "result": data if body["method"] == "tools/list" else {}}
                    self.assertNotIn("b"*64, str(body))
                    self.assertNotIn(ticket, str(body))
                    if stats["turns"] == 2:
                        self.assertNotIn("tools", body)
                        return result(calls=[tool()] if mode == "repeat" else None)
                    calls = [tool("shell" if mode == "unexpected" else "read_object")]
                    return result(calls=calls*2 if mode == "over" else calls)

                if mode == "ok":
                    _, usage = direct.run(value, stats, send)
                    self.assertEqual(usage["input_tokens"], 30)
                    self.assertEqual(stats["tools"], {"read_object": 1})
                else:
                    with self.assertRaises(Rejected):
                        direct.run(value, stats, send)
                self.assertFalse(file.exists())

    def test_no_truncated_or_unmetered_answers(self):
        for mutate in [lambda r: r.pop("usage"), lambda r: r.update(model="other"),
                       lambda r: r["choices"][0].update(finish_reason="length")]:
            reply = result()
            mutate(reply)
            with self.assertRaises(Rejected):
                direct.run(copy.deepcopy(self.value), {}, lambda *args: reply)

    def test_benchmark_replays_identical_inputs_and_checks_outputs(self):
        checks = {}
        cases = list(direct.fixtures())

        def first(data):
            checks[direct.digest(direct.canonical(data))] = next(c["expected"] for c in cases if c["request"] == data)
            answer = json.dumps(checks[direct.digest(direct.canonical(data))])
            data.clear()
            return answer, {"input_tokens": 12, "output_tokens": 5}

        def second(data):
            self.assertIn(direct.digest(direct.canonical(data)), checks)
            return '{"affected":["C"]}', {"input_tokens": 1}

        rows = direct.benchmark(cases, {"a": first, "b": second})
        self.assertEqual(len(rows), 32)
        self.assertTrue(all(x["valid"] == (x["backend"] == "a") for x in rows))
        self.assertNotIn("messages", str(rows))
        self.assertEqual(direct.summarize(rows)["a"]["pairedValid"], 0)
        self.assertEqual(direct.summarize(rows)["a"]["measured"], 16)
        cases[0]["request"]["messages"][0]["content"] = "SDD-MCP/1 anything"
        with self.assertRaises(Rejected):
            direct.benchmark(cases, {"a": first})

    def test_cli_stops_excess_tool_events(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root, "events")
            item = {"type": "item.completed", "item": {"type": "mcp_tool_call", "server": "team_memory"}}
            path.write_bytes((json.dumps(item).encode()+b"\n")*2)
            deadline = adapter.Deadline(time.monotonic(), 120, 120)
            deadline.tool_limit = 1
            with self.assertRaisesRegex(Rejected, "codex-turn-limit"):
                deadline.check(time.monotonic(), path)

    def test_existing_calc8_profiles_survive_refresh_and_refuse_model_switch(self):
        root = Path(__file__).resolve().parents[2]
        allowed = json.loads((root / "platform/orchestrator/src/main/resources/practice/snapshot-transport.json").read_text())
        index = allowed["adapter"].index(direct.digest((root/"local-pilot/codex-adapter/adapter.py").read_bytes()).upper())
        cli = "codex-cli-0.170.0-pilot1"
        gw, protocol = [direct.digest((root/p).read_bytes()).upper() for p in ("local-pilot/codex-adapter/gateway.yml","platform/execution/protocol.py")]
        roles = ("analyst","architect","lead","developer","qa","sdet","devops","operations")
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, {"SDD_CODEX_MODEL": ""}):
            f = Path(folder, "product.json")
            for key in ("beforeRecallAdapter","beforeSessionAdapter","beforeBoundedAdapter","beforeDiagnosticsAdapter","adapter"):
                sha = direct.digest("|".join([allowed[key][index],gw,protocol,cli,""]).encode())
                pins = {k: {"profile":"reasoning","sha256":sha,"revision":cli} for k in roles}
                f.write_text(json.dumps({"modelPins":pins}), encoding="utf-8-sig")
                direct.verify_binding(f,root)
                with patch.dict(os.environ, {"SDD_CODEX_MODEL":direct.profile()}), self.assertRaises(Rejected):
                    direct.verify_binding(f,root)
                pins["qa"]["sha256"]="f"*64
                f.write_text(json.dumps({"modelPins":pins}), encoding="utf-8")
                with self.assertRaises(Rejected):
                    direct.verify_binding(f,root)
