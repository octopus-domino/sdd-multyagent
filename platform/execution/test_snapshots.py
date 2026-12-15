"""Snapshot transport boundary tests without network, model or Podman."""
import base64
import hashlib
import unittest
import uuid
from protocol import Rejected, canonical, MAX_BODY
from snapshots import Snapshots


class SnapshotTest(unittest.TestCase):
    def setUp(self):
        self.cache = Snapshots()
        self.req = dict(runId=str(uuid.uuid4()), requestId=str(uuid.uuid4()), profile="maven-verify",
                        snapshotSha256="a"*64, resource="standard")
        self.sent = 0

    def send(self, raw):
        parts = []
        for pos in range(0, len(raw), 131072):
            chunk = raw[pos:pos+131072]
            digest = hashlib.sha256(chunk).hexdigest()
            item = dict(runId=self.req["runId"], profile=self.req["profile"], sha256=digest, data=None)
            if not self.cache.stage(item)["present"]:
                self.sent += 1
                item["data"] = base64.b64encode(chunk).decode()
                self.assertLess(len(canonical(item)), MAX_BODY)
                self.assertTrue(self.cache.stage(item)["present"])
            parts.append(digest)
        return parts

    def index(self, files):
        self.req["manifest"] = self.send(canonical({path: self.send(value.encode()) for path,value in files.items()}))

    def test_scale_dedup_and_isolation(self):
        files = {"pom.xml":"trusted", "src/main/java/Example.java":"x"+"я"*140000}
        files.update({"src/test/java/T%d.java"%i:"test %d"%i for i in range(2000)})
        self.index(files)
        self.assertEqual(self.cache.resolve(self.req)["files"],files)
        self.sent = 0
        self.index(files)
        self.assertEqual(self.sent,0)
        files["src/test/java/T1.java"]="changed"
        self.index(files)
        self.assertLessEqual(self.sent,3)
        self.assertEqual(self.cache.resolve(self.req)["files"],files)
        for override in (dict(runId=str(uuid.uuid4())),dict(profile="artifact-verify"),dict(files=files),dict(resource="unknown")):
            with self.assertRaises(Rejected):
                self.cache.resolve({**self.req,**override})

    def test_incomplete_or_corrupt_never_executes(self):
        with self.assertRaises(Rejected):
            self.cache.stage(dict(runId=self.req["runId"],profile="maven-verify",sha256="b"*64,data="YQ=="))
        self.index({"pom.xml":"pom","src/test/java/Test.java":"code"})
        self.cache.cache.popitem(last=False)
        with self.assertRaisesRegex(Rejected,"snapshot-missing"):
            self.cache.resolve(self.req)

    def test_policy_still_applies_after_join(self):
        for path,body in (("../x.java","a"),("src/test/java/Test.java","-----BEGIN PRIVATE KEY-----")):
            self.index({"pom.xml":"pom",path:body})
            with self.assertRaises(Rejected):
                self.cache.resolve(self.req)
        self.req["profile"]="artifact-verify"
        self.index({"bundle.json":"a"*(3<<20)})
        with self.assertRaisesRegex(Rejected,"snapshot-capacity"):
            self.cache.resolve({**self.req,"resource":"small"})
        self.assertEqual(len(self.cache.resolve(self.req)["files"]["bundle.json"]),3<<20)
