"""Независимые проверки графа: не подменяют запуск Sphinx-Needs."""
import copy
from pathlib import Path
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"execution"))
import unittest
from graph_rules import graph, no_external_refs, safe_path


class Report:
    """Тестовый сборщик диагностики."""
    def __init__(self):
        self.items = []

    def add(self, rule, tool, status, location, message):
        self.items.append((rule, status, location))

    def failed(self):
        return any(status != "PASS" for _, status, _ in self.items)

    def has(self, rule):
        return any(value == rule for value, _, _ in self.items)


def node(id, kind, links=(), **extra):
    """Фиксированный учебный узел."""
    return dict(id=id, kind=kind, title=id, statement="Синтетический пример", links=list(links), **extra)


def artifact(step, nodes, files=None):
    """Учебный результат одного шага."""
    return dict(stepId=step, nodes=nodes, files=files or {}, apiChange="NONE")


def policy():
    """Минимальный независимый набор правил для теста."""
    return dict(steps={"requirements":["REQUIREMENT","CRITERION"],"architecture":["ADR","INTERFACE"],
        "test-plan":["SCENARIO"]}, requiredKinds={"requirements":["REQUIREMENT","CRITERION"],
        "architecture":["ADR"],"test-plan":["SCENARIO"]}, requiredTargetKinds={
        "CRITERION":["REQUIREMENT"],"ADR":["REQUIREMENT"],"INTERFACE":["ADR","REQUIREMENT"],
        "SCENARIO":["CRITERION"]}, coverage=[dict(at="requirements",target="REQUIREMENT",source="CRITERION"),
        dict(at="test-plan",target="CRITERION",source="SCENARIO")])


def bundle():
    """Три шага без ошибок."""
    return dict(expectedStep="test-plan",architectureReviewRequired=True,artifacts=[
        artifact("requirements",[node("REQ_1","REQUIREMENT"),node("AC_1","CRITERION",["REQ_1"])]),
        artifact("architecture",[node("ADR_1","ADR",["REQ_1"])]),
        artifact("test-plan",[node("TC_1","SCENARIO",["AC_1"])])])


class GraphTests(unittest.TestCase):
    """Проверяет только реализованные правила границ."""
    def check_bundle(self, value):
        report=Report()
        graph(value,policy(),report)
        return report

    def test_web_files_and_browser_evidence(self):
        rules = policy()
        steps = {"code": ["IMPLEMENTATION"], "automated-tests": ["AUTOTEST"]}
        for key in ("steps", "requiredKinds"):
            rules[key].update(steps)
        doc = bundle()
        doc.update(schemaVersion="3.0", expectedStep="automated-tests")
        files = {"src/main/java/App.java": "java", "src/main/resources/static/index.html": "html",
                 "src/main/resources/static/app.js": "js", "src/main/resources/static/main.css": "css"}
        test = {"src/test/java/T.java": "java", "src/test/browser/ui.json":
                '{"cases":[{"id":"AC_UI","steps":[["click","#go"],["text","#out","7"]]}]}'}
        for step, sources in (("code", files), ("automated-tests", test)):
            kind = steps[step][0]
            doc["artifacts"].append(artifact(step, [node(kind+str(i),kind,file=f)
                                                     for i,f in enumerate(sources)],sources))
        def check():
            report=Report()
            graph(doc,rules,report)
            return report
        self.assertFalse(check().failed())
        test["src/test/browser/ui.json"] = '{"cases":[]}'
        self.assertTrue(check().has("UI-SUITE"))
        test.pop("src/test/browser/ui.json")
        self.assertTrue(check().has("UI-TEST"))
        files.pop("src/main/resources/static/index.html")
        self.assertTrue(check().has("UI-ENTRY"))
        files["src/main/resources/static/config.xml"]="xml"
        self.assertTrue(check().has("FILE-POLICY"))

    def test_valid(self):
        self.assertFalse(self.check_bundle(bundle()).failed())

    def test_bpmn_dependencies_need_not_follow_legacy_order(self):
        value=bundle()
        value["schemaVersion"]="3.0"
        value["artifacts"]=[value["artifacts"][0],value["artifacts"][2]]
        self.assertFalse(self.check_bundle(value).failed())
        value["artifacts"].pop(0)
        self.assertTrue(self.check_bundle(value).has("TRC-TARGET"))

    def test_bpmn_current_artifact_must_be_last_and_unique(self):
        value=bundle()
        value["schemaVersion"]="3.0"
        value["artifacts"].append(value["artifacts"][-1])
        self.assertTrue(self.check_bundle(value).has("TRC-ORDER"))

    def test_missing_step(self):
        value=bundle()
        value["artifacts"].pop(1)
        self.assertTrue(self.check_bundle(value).has("TRC-ORDER"))

    def test_missing_reference(self):
        value=bundle()
        value["artifacts"][2]["nodes"][0]["links"]=["AC_UNKNOWN"]
        report=self.check_bundle(value)
        self.assertTrue(report.has("TRC-DANGLING"))
        self.assertTrue(report.has("TRC-TARGET"))
        self.assertTrue(report.has("TRC-COVERAGE"))

    def test_duplicate(self):
        value=bundle()
        value["artifacts"][1]["nodes"][0]["id"]="REQ_1"
        self.assertTrue(self.check_bundle(value).has("TRC-DUPLICATE"))

    def test_wrong_kind(self):
        value=bundle()
        value["artifacts"][1]["nodes"][0]["kind"]="AUTOTEST"
        self.assertTrue(self.check_bundle(value).has("TRC-KIND"))

    def test_cycle_and_forward(self):
        value=bundle()
        value["artifacts"][0]["nodes"][0]["links"]=["ADR_1"]
        report=self.check_bundle(value)
        self.assertTrue(report.has("TRC-CYCLE"))
        self.assertTrue(report.has("TRC-FORWARD"))

    def test_forbidden_file(self):
        value=bundle()
        value["artifacts"][1]["files"]={"../conf.py":"x"}
        self.assertTrue(self.check_bundle(value).has("FILE-POLICY"))

    def test_paths(self):
        self.assertTrue(safe_path("src/main/java/Demo.java"))
        for path in ("../x","/x","a//b",".hidden","a/../b","x\\y","a/-b"):
            self.assertFalse(safe_path(path))

    def test_reference_policy(self):
        self.assertTrue(no_external_refs({"schema":{"$ref":"#/components/schemas/Test"}}))
        for value in ("https://example.invalid/a","file:///tmp/x","other.yaml#/x"):
            self.assertFalse(no_external_refs({"schema":{"$ref":value}}))
        self.assertFalse(no_external_refs({"schema":{"$id":"https://example.invalid"}}))


if __name__ == "__main__":
    unittest.main()
