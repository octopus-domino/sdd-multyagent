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
