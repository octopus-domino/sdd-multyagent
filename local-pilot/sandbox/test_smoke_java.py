"""Acceptance retry policy without requiring Podman or a WSL installation."""
from contextlib import redirect_stdout
from importlib.util import module_from_spec, spec_from_file_location
from io import StringIO
from pathlib import Path
import unittest
from unittest.mock import patch, Mock

spec = spec_from_file_location("smoke_java", Path(__file__).with_name("smoke-java.py"))
smoke = module_from_spec(spec)
spec.loader.exec_module(smoke)
IMAGE = "sha256:" + "a" * 64
TIMEOUT = (None, "timeout", b"")
OK = (0, None, b"JAVA_ISOLATION_PROBE_OK")


class SmokeTests(unittest.TestCase):
    def setUp(self):
        def replace(target, attr):
            ctx = patch.object(target, attr)
            self.addCleanup(ctx.stop)
            return ctx.start()
        self.process = replace(smoke, "bounded_process")
        self.podman = replace(smoke.subprocess, "run")
        self.podman.return_value = Mock(returncode=0, stdout=b"status=running")
        self.sleep = replace(smoke.time, "sleep")
        stream = redirect_stdout(StringIO())
        self.addCleanup(stream.__exit__, None, None, None)
        self.log = stream.__enter__()

    def test_probe_only_never_retries_or_admits(self):
        with patch.object(smoke.sys, "argv", ["smoke-java.py", IMAGE, "--probe-only"]), \
                patch.object(smoke, "check_host") as check:
            self.process.return_value = TIMEOUT
            with self.assertRaises(smoke.ProbeTimeout):
                smoke.main()
            check.assert_called_once_with(IMAGE)
            self.process.assert_called_once()
            self.process.return_value = OK
            smoke.main()
            self.assertEqual(self.process.call_count, 2)
            self.assertNotIn("SDD_SANDBOX_IMAGE_ID=", self.log.getvalue())

    def test_graph_storage_space(self):
        self.podman.return_value.stdout = b'{"store":{"graphRoot":"/graph","graphDriverName":"vfs"}}'
        with patch.object(smoke.os, "statvfs", return_value=Mock(
                f_bavail=262144, f_frsize=4096, f_favail=510)) as stat:
            smoke.storage_report()
            stat.assert_called_once_with("/graph")
        self.assertIn("driver=vfs free=1.00 GiB free_inodes=510", self.log.getvalue())

    def test_live_process_names_only(self):
        self.podman.side_effect = [Mock(returncode=0, stdout=b"running"),
                                    Mock(returncode=0, stdout=b"2 00:01 javac")]
        smoke.snapshot("probe", 5)
        self.assertEqual(self.podman.call_args.args[0][-5:], ["top", "probe", "pid", "etime", "comm"])
        self.assertIn("javac", self.log.getvalue())

    def test_observer_timeout_does_not_override_result(self):
        self.podman.side_effect = smoke.subprocess.TimeoutExpired("inspect", 3)
        smoke.snapshot("probe", 5)
        self.assertIn("TimeoutExpired", self.log.getvalue())
        self.podman.assert_called_once()

    def test_cold_start(self):
        self.process.side_effect = [TIMEOUT, OK]
        smoke.verify_java(IMAGE)
        jobs = [call.args[0] for call in self.process.call_args_list]
        self.assertEqual(len(jobs), 2)
        names = [cmd[cmd.index("--name") + 1] for cmd in jobs]
        self.assertNotEqual(*names)
        self.assertEqual([cmd for cmd in jobs], [smoke.command(IMAGE, n) for n in names])
        self.assertEqual([c.args[0][-1] for c in self.podman.call_args_list if "rm" in c.args[0]], names)
        self.assertIn("status=running", self.log.getvalue())
        self.sleep.assert_called_once_with(5)

    def test_second_timeout_blocks_admission(self):
        self.process.return_value = TIMEOUT
        with self.assertRaises(smoke.ProbeTimeout):
            smoke.verify_java(IMAGE)
        self.assertEqual(self.process.call_count, 2)

    def test_cleanup_required(self):
        self.process.return_value = TIMEOUT
        self.podman.return_value.returncode = 1
        with self.assertRaisesRegex(RuntimeError, "Cleanup not confirmed"):
            smoke.verify_java(IMAGE)
        self.process.assert_called_once()

    def test_missing_marker_blocks_admission(self):
        self.process.return_value = (0, None, b"")
        with self.assertRaises(RuntimeError):
            smoke.verify_java(IMAGE)
        self.process.assert_called_once()

    def test_no_retry_for_builds(self):
        self.process.return_value = TIMEOUT
        with self.assertRaises(smoke.ProbeTimeout):
            smoke.run(IMAGE, "maven-verify", {}, 0, "offline Maven")
        self.process.assert_called_once()


if __name__ == "__main__":
    unittest.main()
