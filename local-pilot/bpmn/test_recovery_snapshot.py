import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import recovery_snapshot as snap

@unittest.skipUnless(snap.os.name=="posix", "WSL private file permissions")
class RecoveryTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.root = Path(d.name)
        self.name = "a"*32

    def test_bad_id_and_tamper(self):
        with self.assertRaises(ValueError):
            snap.validate("../x")
        archive = self.root / (self.name + ".dump")
        archive.write_bytes(b"original")
        meta = archive.with_suffix(".json")
        meta.write_text(json.dumps({"sha256":snap.digest(archive)}))
        for f in (archive, meta):
            f.chmod(0o600)
        snap.read_archive(self.root, self.name)
        archive.write_bytes(b"altered")
        with self.assertRaises(ValueError):
            snap.read_archive(self.root, self.name)

    def test_changed_progress_blocks_even_dump(self):
        with patch.object(Path,"home",return_value=self.root),patch.object(snap.subprocess,"run") as run:
            run.return_value.stdout=b"1|121|8|9|3|"+b"a"*64
            previous = snap.os.umask(0o077)
            try:
                with self.assertRaisesRegex(ValueError,"before snapshot"):
                    snap.local(self.name,True,"live","img","db","progress","b"*64)
            finally:
                snap.os.umask(previous)
            run.assert_called_once()
            self.assertIn("psql",run.call_args.args[0])
            self.assertFalse(list(self.root.rglob("*.dump")))

    def test_v1_archive_uses_original_digest_and_no_live_query(self):
        folder=self.root/".sdd-bpmn-recovery"
        folder.mkdir(mode=0o700)
        archive=folder/(self.name+".dump")
        archive.write_bytes(b"v1")
        archive.chmod(0o600)
        manifest=archive.with_suffix(".json")
        manifest.write_text(json.dumps(dict(sha256=snap.digest(archive),progress="legacy",
            database="db",image="img",roles=[])))
        manifest.chmod(0o600)
        def run(args,**kw):
            self.assertNotIn("live",args)
            out=b""
            if "run" in args:out=b"e"*64
            if "cat" in args:out=b"postgres"
            if "psql" in args:out={b"SELECT 1;":b"1",b"old":b"legacy"}[kw["input"]]
            return snap.subprocess.CompletedProcess(args,0,out)
        with patch.object(Path,"home",return_value=self.root),patch.object(snap.subprocess,"run",run),patch("builtins.print"):
            previous=snap.os.umask(0o077)
            try:
                snap.local(self.name,False,"live","img","db","new",legacy_sql="old")
            finally:
                snap.os.umask(previous)

    def test_restore_never_targets_source(self):
        target = "e"*64
        calls = []
        def run(args, **kw):
            calls.append(args)
            data = b""
            if "pg_dump" in args:
                kw["stdout"].write(b"archive")
            elif "run" in args:
                self.assertIn("--network=none",args)
                data = target.encode()
            elif "cat" in args:
                data = b"postgres"
            elif "psql" in args:
                data = {b"SELECT 1;":b"1",b"progress":b"1|2|3|4|5|"+b"a"*64}.get(kw["input"],b"")
            elif "pg_restore" in args:
                self.assertIn(target,args)
                self.assertNotIn("live",args)
                self.assertEqual(kw["stdin"].read(),b"archive")
                raise RuntimeError("restore failed")
            return snap.subprocess.CompletedProcess(args,0,data)
        with patch.object(Path,"home",return_value=self.root),patch.object(snap.subprocess,"run",run):
            previous = snap.os.umask(0o077)
            try:
                with self.assertRaisesRegex(RuntimeError,"restore failed"):
                    snap.local(self.name,True,"live","img","db","progress")
            finally:
                snap.os.umask(previous)
        self.assertEqual(calls[-1][-4:],["rm","-f","-v",target])

if __name__ == "__main__":
    unittest.main()
