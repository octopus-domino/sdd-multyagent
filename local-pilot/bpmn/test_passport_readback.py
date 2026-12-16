"""Non-mutating acceptance contract for the product runtime and role catalog."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch
import json
import os

here = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("runtime_check", here / "check-bpmn-runtime.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class PassportReadback(unittest.TestCase):
    def setUp(self):
        resources = here.parents[1] / "platform/orchestrator/src/main/resources/roles"
        rows = []
        for path in sorted(resources.glob("*.md")):
            if path.stem == "team":
                continue
            contract = path.read_text(encoding="utf-8")
            owner = "developer" if path.stem == "frontend" else path.stem
            rows.append(dict(role=path.stem, contract=contract, contractSha256=check.digest(contract),
                             reviewer=owner+"-reviewer", profile="reasoning", modelRevision="r1",
                             modelSha256="a"*64))
        rules = (resources / "team.md").read_text(encoding="utf-8")
        self.passports = dict(teamId="t", executionProfile="demo", roles=rows, teamContract=rules,
                              teamContractSha256=check.digest(rules))
        models = {r["role"]: "reasoning" for r in rows if r["role"] != "frontend"}
        self.catalog = dict(profile="demo", defaults=dict(kaneo=dict(teamId="t"), models=models))
        self.frontend = next(r for r in rows if r["role"] == "frontend")

    def verify(self):
        check.check_passports("t", self.catalog, self.passports)

    def test_real_catalog(self):
        self.verify()

    def test_product_acceptance_keeps_denials_and_reaches_knowledge(self):
        actors = ["operator", "analyst-reviewer"] + [f"review-{i}" for i in range(10)]
        clients = [dict(id=a, token=a, permissions=["read"]) for a in actors]
        config = {"pilot": {"access": {"clients": clients}}, "sdd": {"bpmn": {"product": {"enabled": True}}}}
        calls = []

        def get(path, token="", expected=200):
            calls.append((path, token, expected))
            if expected != 200:
                return {}
            if path=="/v1/auth/config":
                return {"mode":"pilot"}
            if path.endswith("/me"):
                return dict(id=token, scope="demo", permissions=["read"])
            if path.endswith("/teams"):
                return [dict(id="t", editable=token=="operator")]
            if path.endswith("/templates"):
                return [dict(id="SDD_KaneoIntakeCheck")]
            if path.endswith("/roles"):
                return self.passports
            if path.endswith("/passports"):
                return self.catalog
            if "/documents/CALC-" in path:
                return dict(documentId=path.split("/")[-1], content="demo", sha256=check.digest("demo"))
            return []

        with patch.dict(os.environ, {"SDD_BPMN_OPERATOR_TOKEN": actors[0], "SDD_BPMN_ANALYST_TOKEN": actors[1],
                                    "SPRING_APPLICATION_JSON": json.dumps(config)}, clear=True), patch.object(check, "get", get):
            check.main()
        self.assertIn(("/v1/bpmn/teams/t/runtime/passports", actors[1], 403), calls)
        self.assertIn(("/v1/workspace/knowledge/documents/CALC-QUALITY", actors[1], 200), calls)

    def test_missing_frontend(self):
        self.passports["roles"].remove(self.frontend)
        with self.assertRaisesRegex(RuntimeError, "missing=frontend"):
            self.verify()

    def test_duplicate(self):
        self.passports["roles"].append(self.frontend)
        with self.assertRaisesRegex(RuntimeError, "Duplicate"):
            self.verify()

    def test_unexpected_executor(self):
        self.catalog["defaults"]["models"]["frontend"] = "reasoning"
        with self.assertRaisesRegex(RuntimeError, "assignments"):
            self.verify()

    def test_shared_binding(self):
        for field in ("reviewer", "profile", "modelRevision", "modelSha256"):
            previous = self.frontend[field]
            self.frontend[field] = "different"
            with self.subTest(field=field), self.assertRaisesRegex(RuntimeError, field):
                self.verify()
            self.frontend[field] = previous

    def test_tampering(self):
        for row, key in ((self.frontend, "contract"), (self.passports, "teamContract"),
                         (self.passports, "teamId"), (self.catalog, "profile")):
            row[key] += "!"
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.verify()
            row[key] = row[key][:-1]


if __name__ == "__main__":
    unittest.main()
