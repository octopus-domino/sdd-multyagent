"""Изолированные проверки протокола, квитанций и формирования команды.
Не запускают Podman или пользовательский код. Реальная изоляция проверяется отдельно.
"""
import copy
import os
from pathlib import Path
import tempfile
import unittest
import uuid
from protocol import Rejected, decode, digest, execution
from sandbox import command
from tool_gateway import Receipts


def payload():
    """Создаёт синтетический вход без доступа к реальным материалам."""
    return dict(requestId=str(uuid.uuid4()), runId=str(uuid.uuid4()), snapshotSha256="a"*64,
                profile="java-verify", files={"PilotTest.java": "class PilotTest {}"})


class ProtocolTest(unittest.TestCase):
    """Проверяет запреты на управляющие поля и пути."""

    def test_valid(self):
        value = payload()
        self.assertEqual(value, execution(value))
        self.assertEqual(digest(value), digest(dict(reversed(list(value.items())))))

    def test_paths(self):
        for path in ("../PilotTest.java", "/tmp/PilotTest.java", ".mvn/PilotTest.java",
                     "C:\\PilotTest.java", "a/../PilotTest.java", "a//PilotTest.java", "-x.java"):
            with self.subTest(path=path):
                value = payload()
                value["files"][path] = "x"
                with self.assertRaises(Rejected):
                    execution(value)

    def test_fields(self):
        for field in ("command", "args", "image", "mount", "url", "env"):
            with self.subTest(field=field):
                value = payload()
                value[field] = "not-allowed"
                with self.assertRaises(Rejected):
                    execution(value)

    def test_secret_and_limits(self):
        for content in ("-----BEGIN PRIVATE KEY-----", "x"*32769, "a\x00b"):
            value = payload()
            value["files"]["PilotTest.java"] = content
            with self.assertRaises(Rejected):
                execution(value)

    def test_duplicate_keys(self):
        with self.assertRaises(Rejected):
            decode(b'{"profile":"a","profile":"b"}')

    def test_maven(self):
        value = payload()
        value["profile"] = "maven-verify"
        value["files"] = {"pom.xml": "<project/>"}
        with self.assertRaises(Rejected):
            execution(value)
        value["files"]["src/test/java/FixtureTest.java"] = "class FixtureTest {}"
        self.assertEqual(value, execution(value))


class ReceiptTest(unittest.TestCase):
    """Проверяет неизменяемость, конфликт снимка и повтор после перезапуска."""

    def test_receipt(self):
        with tempfile.TemporaryDirectory() as temp:
            path = str(Path(temp) / "receipt.db")
            store = Receipts(path)
            value = payload()
            self.assertTrue(store.start(value))
            self.assertFalse(store.start(value))
            changed = copy.deepcopy(value)
            changed["files"]["PilotTest.java"] += " "
            with self.assertRaises(Rejected):
                store.start(changed)
            query = dict(receiptId=value["requestId"], runId=value["runId"],
                         snapshotSha256=value["snapshotSha256"])
            self.assertEqual("RUNNING", store.evidence(query)["status"])
            store.finish(value["requestId"], {"status": "FAIL", "reason": "synthetic"})
            with self.assertRaises(RuntimeError):
                store.finish(value["requestId"], {"status": "PASS"})
            store.db.close()
            store = Receipts(path)
            self.assertEqual("FAIL", store.evidence(query)["status"])
            self.assertFalse(store.start(value))
            query["snapshotSha256"] = "b"*64
            with self.assertRaises(Rejected):
                store.evidence(query)
            store.db.close()


class SandboxCommandTest(unittest.TestCase):
    """Проверяет неизменность параметров запуска, не фактическую изоляцию ядра."""

    def test_policy(self):
        args = command("sha256:"+"a"*64, "sdd-"+"0"*32)
        for option in ("--network=none", "--pull=never", "--read-only", "--cap-drop=ALL",
                       "--security-opt=no-new-privileges", "--image-volume=ignore", "--unsetenv-all",
                       "--memory=768m", "--pids-limit=128", "--timeout=60"):
            self.assertIn(option, args)
        self.assertNotIn("--privileged", args)
        self.assertFalse(any(arg.startswith(("--volume", "--mount", "--device")) for arg in args))
        with self.assertRaises(ValueError):
            command("latest", "sdd-"+"0"*32)


if __name__ == "__main__":
    unittest.main()
