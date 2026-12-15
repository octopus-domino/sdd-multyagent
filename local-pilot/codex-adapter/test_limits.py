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
