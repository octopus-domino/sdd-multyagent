"""Доверенная конфигурация Sphinx. Генерируемые RST содержат только ID и типы."""
extensions = ["sphinx_needs"]
project = "SDD artifact validation"
master_doc = "index"
version = "1.0"
needs_json_remove_defaults = False
needs_id_regex = r"^[A-Z][A-Z0-9_]{2,63}$"
needs_id_required = True
needs_report_dead_links = True
needs_build_json = True
needs_types = [
    dict(directive=kind.lower(), title=kind, prefix=kind + "_", color="#E5E9ED", style="node")
    for kind in ("REQUIREMENT", "CRITERION", "ADR", "ARCH_MODEL", "INTERFACE", "SCENARIO",
                 "CONTRACT_TEST", "TASK", "IMPLEMENTATION", "AUTOTEST", "REVIEW", "DEPLOYMENT", "RUNBOOK")
]
needs_links = {"links": {"allow_dead_links": False}}
# Порядок проверок и применимость задаются доверенным policy.json, не моделью.
import json
from pathlib import Path
policy = json.loads((Path(__file__).parent / "policy.json").read_text(encoding="utf-8"))
needs_schema_definitions = {"schemas": [
    {"id": "link-" + kind.lower() + "-" + target.lower(), "select": {"properties": {"type": {"const": kind.lower()}}},
     "validate": {"network": {"links": {"contains": {"local": {"properties": {"type": {"const": target.lower()}}}}, "minContains": 1}}}}
    for kind, targets in policy["requiredTargetKinds"].items() for target in targets
]}

# Проверка входящих связей активируется только после соответствующего этапа.
stage = json.loads((Path(__file__).parent / "stage.json").read_text(encoding="utf-8"))
step = stage["step"]
order = list(policy["steps"])
for rule in policy["coverage"]:
    active = stage.get("presentSteps")
    if (rule["at"] in active) if active is not None else (order.index(rule["at"]) <= order.index(step)):
        needs_schema_definitions["schemas"].append({
            "id": "coverage-" + rule["target"].lower() + "-" + rule["source"].lower(),
            "select": {"properties": {"type": {"const": rule["target"].lower()}}},
            "validate": {"network_back": {"links": {"contains": {"local": {"properties": {
                "type": {"const": rule["source"].lower()}}}}, "minContains": 1}}}
        })
