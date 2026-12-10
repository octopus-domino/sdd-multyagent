"""Проверки адаптера на синтетических отчётах; реальные CLI не запускаются."""
from pathlib import Path
import json
import unittest
from diagnostics import findings, location


class DiagnosticsTest(unittest.TestCase):
    def test_spectral(self):
        raw = json.dumps([{"code":"operation-operationId","severity":0,"source":"/work/openapi.json",
                           "range":{"start":{"line":8}}}]).encode()
        self.assertEqual(findings("spectral",raw,Path("/work")),
                         [("operation-operationId","openapi.json:9","FAIL")])

    def test_numeric_spectral_code(self):
        raw = b'[{"code":123,"severity":0,"source":"/work/openapi.json","range":{"start":{"line":4}}}]'
        self.assertEqual(findings("spectral",raw,Path("/work")),
                         [("SPECTRAL-CODE-123","openapi.json:5","FAIL")])

    def test_warning(self):
        raw = b'[{"code":"tags","severity":1,"source":"/work/openapi.json"}]'
        self.assertEqual(findings("spectral",raw,Path("/work"))[0][2],"WARN")

    def test_checkstyle(self):
        raw = b'<checkstyle><file name="/work/Foo.java"><error line="3" source="MissingJavadocMethod"/></file></checkstyle>'
        self.assertEqual(findings("checkstyle",raw,Path("/work")),[("MissingJavadocMethod","Foo.java:3","FAIL")])

    def test_pmd_errors(self):
        raw = b'{"files":[],"processingErrors":[{}],"configurationErrors":[]}'
        self.assertEqual(findings("pmd",raw,Path("/work")),[("PMD-EXECUTION","bundle","ERROR")])

    def test_shellcheck(self):
        raw = b'[{"code":2086,"file":"/work/deploy/check.sh","line":4}]'
        self.assertEqual(findings("shellcheck",raw,Path("/work")),[("SC2086","deploy/check.sh:4","FAIL")])

    def test_path_redacted(self):
        self.assertEqual(location("/private/secret",1,Path("/work")),"bundle")

    def test_invalid_report(self):
        with self.assertRaises(ValueError):
            findings("spectral",b'{}',Path("/work"))
        with self.assertRaises(ValueError):
            findings("checkstyle",b'<checkstyle/>',Path("/work"))


if __name__ == "__main__":
    unittest.main()
