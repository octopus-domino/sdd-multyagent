import hashlib
import json
import unittest
from compile_policy import command,validate

class CompilerTest(unittest.TestCase):
    def test_isolation_and_digest(self):
        with self.assertRaises(ValueError):
            command("latest")
        args=command("sha256:"+"a"*64)
        self.assertIn("--network=none",args)
        self.assertIn("--read-only",args)
        raw=b"model"
        report=dict(schema="SDD-DMN/1",sha256=hashlib.sha256(raw).hexdigest(),cases=[
            dict(stage=i,phase="CREATE",change="JAVA",risk="HIGH") for i in range(1008)])
        validate(raw,json.dumps(report))
        with self.assertRaises(ValueError):
            validate(b"other",json.dumps(report))
        report["cases"][1]=report["cases"][0]
        with self.assertRaises(ValueError):
            validate(raw,json.dumps(report))

if __name__=="__main__":
    unittest.main()
