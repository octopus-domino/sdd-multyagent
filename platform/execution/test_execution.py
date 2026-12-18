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


class CoverageTests(unittest.TestCase):
    def test_strict_csv_and_compatible_wire_formats(self):
        import json
        import tempfile
        from pathlib import Path
        from runner import coverage_counts
        from sandbox import observation
        keys = [k+"_"+s for k in ("LINE","METHOD","BRANCH","INSTRUCTION") for s in ("COVERED","MISSED")]
        with tempfile.TemporaryDirectory() as d:
            path = Path(d)/"summary.csv"
            path.write_text("PACKAGE,CLASS,"+",".join(keys)+"\na,A"+",2"*8+"\na,B"+",3"*8+"\n")
            counts = coverage_counts(path)
            self.assertEqual(dict.fromkeys(keys, 5), counts)
            path.write_text(path.read_text()+"a,A"+",1"*8+"\n")
            self.assertEqual({}, coverage_counts(path))
        methods = {"a"*64:"PASS"}
        def packet():
            return b"SDD-JUNIT/2 "+json.dumps(dict(methods=methods,coverage=counts)).encode()+b"\n"
        self.assertEqual((methods, counts), observation(packet()))
        counts["LINE_MISSED"] = True
        self.assertIsNone(observation(packet()))
        counts["extra"] = 2
        self.assertIsNone(observation(packet()))
        self.assertEqual((methods, {}), observation(b"SDD-JUNIT/1 "+json.dumps(methods).encode()))

    def test_offline_image_requires_verified_jars(self):
        import build_coverage as builder
        import tempfile, hashlib, zipfile
        from unittest.mock import patch
        from types import SimpleNamespace
        from pathlib import Path
        with tempfile.TemporaryDirectory() as d:
            args = SimpleNamespace(base="local/java@sha256:"+"b"*64)
            for name, entry in (("agent","agent/rt/RT"),("cli","cli/internal/Main")):
                path = Path(d)/(name+".jar")
                with zipfile.ZipFile(path, "w") as jar:
                    jar.writestr("org/jacoco/"+entry+".class", b"fixture")
                setattr(args,name,path)
                setattr(args,name+"_sha256",hashlib.sha256(path.read_bytes()).hexdigest())
            def fake(command, check):
                self.assertIn("--network=none",command)
                self.assertIn("--pull=never",command)
                self.assertTrue((Path(command[-1])/"tool_registry.py").is_file())
                self.assertIn("COPY agent.jar cli.jar", (Path(command[-1])/"Containerfile").read_text())
                (Path(command[-1])/"image.id").write_text("candidate")
            with patch.object(builder.subprocess,"run",side_effect=fake):
                self.assertEqual("candidate",builder.build(args))
                args.agent_sha256="0"*64
                with self.assertRaises(ValueError):
                    builder.build(args)


class ToolTest(unittest.TestCase):
    def row(self,name,phase="source",needs=None):
        return dict(name=name,phase=phase,needs=needs or [],stages=["code"],timeout=5,sha256="0"*64)

    def test_bundle_requires_manifest_and_executable_pins(self):
        import build_coverage as builder
        from pathlib import Path
        import hashlib, tempfile, json
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            script=root/"check"
            script.write_bytes(b"approved")
            row=dict(self.row("check"),sha256=hashlib.sha256(script.read_bytes()).hexdigest())
            manifest=root/"registry.json"
            manifest.write_bytes(json.dumps([row]).encode())
            digest=hashlib.sha256(manifest.read_bytes()).hexdigest()
            target=root/"stage"
            self.assertIn("COPY",builder.bundle(root,digest,target))
            self.assertEqual({"registry.json","check"},{p.name for p in target.iterdir()})
            script.write_bytes(b"modified")
            with self.assertRaises(ValueError):
                builder.bundle(root,digest,root/"bad")
            with self.assertRaises(ValueError):
                builder.bundle(root,"0"*64,root/"other")

    def test_changed_input_cannot_receive_success(self):
        from unittest.mock import patch
        import tool_registry as registry
        from pathlib import Path
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            path=Path(d)/"A.java"
            path.write_bytes(b"before")
            def change(*args,**kw):
                path.write_bytes(b"after")
                return registry.subprocess.CompletedProcess([],0)
            with patch.object(registry.subprocess,"run",side_effect=change),patch("builtins.print") as log:
                code=registry.execute(registry.plan([self.row("test")]),"source",Path(d),"a"*64,{"A.java":"before"})
                self.assertEqual(125,code)
                self.assertIn('"code":125',log.call_args.args[0])

    def test_schedule(self):
        import tool_registry as registry
        self.assertEqual(16,len(registry.STAGES))
        rows=[self.row("z"),self.row("a",needs=["z"]),self.row("b","web",["a"])]
        self.assertEqual([x.name for x in registry.plan(rows)],["z","a","b"])
        for bad in ([self.row("../x")],rows*2,[self.row("a",needs=["a"])],
                    [self.row("a",needs=["b"]),self.row("b","web")],[dict(rows[0],args=["foo"])]):
            with self.assertRaises(ValueError):
                registry.plan(bad)

    def test_failure_fences_dependents(self):
        from unittest.mock import patch
        import tool_registry as registry
        tools=registry.plan([self.row("a"), self.row("b",needs=["a"])])
        with patch.object(registry.subprocess,"run") as call, patch("builtins.print") as log:
            call.return_value.returncode=22
            self.assertEqual(22,registry.execute(tools,"source","/work","0"*64))
            call.assert_called_once()
            self.assertEqual(["/opt/sdd/tools/a"],call.call_args.args[0])
            self.assertIn('"code":22',log.call_args.args[0])
            call.side_effect=registry.subprocess.TimeoutExpired("a",5)
            self.assertEqual(124,registry.execute(tools,"source","/work","0"*64))

if __name__ == "__main__":
    unittest.main()
