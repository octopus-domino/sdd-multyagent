"""Изолированные проверки протокола и формирования команды.
Не запускают Podman или пользовательский код. Реальная изоляция проверяется отдельно.
"""
import copy
import unittest
import uuid
from protocol import Rejected, decode, digest, execution
from sandbox import command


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


    def test_browser_suite_is_declarative_and_mandatory(self):
        value = payload()
        value["profile"] = "maven-verify"
        index = "src/main/resources/static/index.html"
        suite = "src/test/browser/ui.json"
        files = value["files"] = {"pom.xml": "pom", "src/test/java/T.java": "test", index: "ok"}
        with self.assertRaises(Rejected):
            execution(value)
        valid = '{"cases":[{"id":"AC_UI","steps":[["click","#go"],["text","#out","7"]]}]}'
        for bad in [valid.replace("click","evaluate"), valid.replace("text","press"),
                    valid.replace("click","visible"), '{"cases":[]}', valid.replace('"id"', '"url":"file:///tmp/x","id"')]:
            files[suite] = bad
            with self.assertRaises(Rejected):
                execution(value)
        files[suite] = valid
        execution(value)
        for path in ["src/main/resources/static/evil.xml","src/test/browser/evil.js","src/main/java/not.js"]:
            files[path] = "x"
            with self.assertRaises(Rejected):
                execution(value)
            del files[path]
        del files[index]
        with self.assertRaises(Rejected):
            execution(value)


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


class MethodEvidenceTest(unittest.TestCase):
    def test_observation_never_relaxes_console_limit(self):
        from sandbox import output_within_limit, OUTPUT_LIMIT
        full = b"x" * OUTPUT_LIMIT
        marker = b"\nSDD-JUNIT/1 {}\n"
        self.assertTrue(output_within_limit(full + marker))
        self.assertFalse(output_within_limit(full + b"x" + marker))
        self.assertFalse(output_within_limit(full + marker * 2))
        self.assertFalse(output_within_limit(full + marker + b"spoof"))
        self.assertFalse(output_within_limit(full + b"x"))

    def test_scoped_reports(self):
        from runner import junit_methods
        from sandbox import reported_methods
        import hashlib
        import json
        import tempfile
        from pathlib import Path
        with tempfile.TemporaryDirectory() as root:
            folder = Path(root) / "target/surefire-reports"
            folder.mkdir(parents=True)
            file = folder / "TEST-Sum.xml"
            file.write_text('<testsuite tests="3"><testcase classname="a.Sum" name="SCN_ADD"/><testcase classname="a.Sum" name="SCN_SUB"><skipped/></testcase><testcase classname="a.Sum" name="SCN_DIV"><failure/></testcase></testsuite>')
            items = junit_methods(Path(root))
            self.assertEqual(items[hashlib.sha256(b"a.Sum#SCN_ADD").hexdigest()], "PASS")
            self.assertEqual(sorted(items.values()), ["FAIL", "PASS", "SKIP"])
            packet = b"SDD-JUNIT/1 " + json.dumps(items).encode() + b"\n"
            self.assertEqual(items, reported_methods(packet))
            self.assertFalse(reported_methods(packet*2))
            self.assertFalse(reported_methods(packet+b"extra"))
            self.assertFalse(reported_methods(b"SDD-JUNIT/1 broken"))
            (folder / "TEST-copy.xml").write_bytes(file.read_bytes())
            self.assertFalse(junit_methods(Path(root)))


if __name__ == "__main__":
    unittest.main()
