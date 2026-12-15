"""Доверенный валидатор JSON-пакета, выполняемый в изолированном образе.
Ни один исходник, конфигурация или текст агента не исполняется.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from graph_rules import graph, no_external_refs, policy_for
from diagnostics import findings

ROOT = Path(__file__).resolve().parent
POLICY_FILES = ("typed-artifact.schema.json", "artifact-bundle.schema.json", "validation-report.schema.json", "architecture-model.schema.json",
                "policy.json", "spectral.yaml", "checkstyle.xml", "pmd.xml", "api-baselines.json", "sphinx-conf.py", "graph_rules.py", "diagnostics.py", "validator.py", "protocol.py")
METHODS = {"get", "put", "post", "delete", "options", "head", "patch", "trace"}


def strict_load(text):
    """Отвергает неоднозначные ключи и нечисловые константы."""
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ValueError("duplicate key")
            result[key] = value
        return result
    return json.loads(text, object_pairs_hook=pairs, parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))


def policy_digest():
    """Хеш доверенных правил и адаптера; версия образа фиксируется отдельно."""
    h = hashlib.sha256()
    for name in POLICY_FILES:
        h.update(name.encode() + b"\0" + hashlib.sha256((ROOT / name).read_bytes()).digest())
    registry = strict_load((ROOT / "api-baselines.json").read_text(encoding="utf-8"))
    for service, entry in sorted(registry["baselines"].items()):
        name = entry["file"]
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,79}\\.json", name):
            raise ValueError("Invalid trusted baseline path")
        data = (ROOT / "baselines" / name).read_bytes()
        if hashlib.sha256(data).hexdigest() != entry["sha256"]:
            raise ValueError("Baseline hash mismatch")
        h.update(service.encode() + b"\0" + hashlib.sha256(data).digest())
    return h.hexdigest()


class Report:
    """Стабильный ограниченный отчёт; сообщения не содержат сырые выводы инструментов."""
    def __init__(self, raw):
        self.data = dict(schemaVersion="1.0", policySha256=policy_digest(),
                         bundleSha256=hashlib.sha256(raw).hexdigest(), status="ERROR", checks=[])

    def add(self, rule, tool, status, location, message):
        if len(self.data["checks"]) >= 79:
            if not any(c["ruleId"] == "LIMIT" for c in self.data["checks"]):
                self.data["checks"].append(dict(ruleId="LIMIT", validator="sdd", status="ERROR",
                    location="bundle", message="Превышен предел результатов."))
            return
        self.data["checks"].append(dict(ruleId=rule[:80], validator=tool[:40], status=status,
                                       location=location[:200], message=message[:240]))

    def failed(self):
        return any(c["status"] in ("FAIL", "ERROR", "NOT_RUN") for c in self.data["checks"])

    def finish(self):
        states = {c["status"] for c in self.data["checks"]}
        self.data["status"] = "ERROR" if states & {"ERROR", "NOT_RUN"} else "FAIL" if "FAIL" in states else "PASS"
        return self.data


def schema_check(value, name, report, location):
    """Проверяет только встроенную доверенную схему; внешние схемы не загружаются."""
    try:
        from jsonschema import Draft202012Validator
        schema = strict_load((ROOT / name).read_text(encoding="utf-8"))
        Draft202012Validator.check_schema(schema)
        errors = list(Draft202012Validator(schema).iter_errors(value))
    except Exception:
        report.add("SCHEMA-ENGINE", "jsonschema", "ERROR", location, "Валидатор или доверенная схема недоступны.")
        return False
    if errors:
        for error in errors[:20]:
            # Не выводить ошибочное значение и пользовательские имена ключей.
            safe_fields = {"systems","services","interfaces","relationships","id","system","from","to",
                           "operationId","nodes","links","files","stepId","apiChange","views","artifacts",
                           "kind","title","statement","name","description","schemaVersion","content"}
            parts = [str(x) if type(x) is int or (isinstance(x,str) and x in safe_fields) else "*"
                     for x in error.absolute_path]
            place = location + ("#/" + "/".join(parts) if parts else "")
            report.add("SCHEMA-" + str(error.validator), "jsonschema", "FAIL", place,
                       "Нарушена схема: " + str(error.validator))
        return False
    report.add("SCHEMA", "jsonschema", "PASS", location, "Структура соответствует схеме.")
    return True


def run_tool(args, cwd, report, rule, tool, env=None, accept=(0,), fail_codes=(1,), structured=False):
    """Фиксированный argv, без shell; вывод ограничен и никогда не передаётся модели целиком."""
    try:
        with tempfile.TemporaryFile(dir=cwd) as output, tempfile.TemporaryFile(dir=cwd) as errors:
            result = subprocess.run(args, cwd=cwd, stdin=subprocess.DEVNULL, stdout=output,
                                    stderr=errors, env=env, timeout=40, check=False)
            if output.tell() > 2 * 1024 * 1024 or errors.tell() > 2 * 1024 * 1024:
                report.add(rule, tool, "ERROR", "bundle", "Вывод валидатора превышает предел.")
                return False
            if structured:
                output.seek(0)
                diagnostics = findings(tool, output.read(), cwd)
                for finding, place, status in diagnostics:
                    messages = {
                        "operation-tags": "Укажите теги операции API.",
                        "operation-operationId": "Укажите уникальный operationId операции.",
                        "operation-operationId-unique": "operationId не должен повторяться.",
                        "operation-description": "Укажите описание операции API.",
                        "operation-success-response": "Опишите успешный HTTP-ответ операции.",
                        "sdd-error-response": "Добавьте стандартный ответ default с описанием ошибки.",
                        "oas3-api-servers": "Укажите допустимый список servers.",
                        "oas3-schema": "Структура OpenAPI не соответствует схеме указанной версии.",
                        "invalid-ref": "Проверьте существование локальной ссылки $ref.",
                        "parser": "Не удалось корректно разобрать документ."
                    }
                    report.add(finding, tool, status, place, messages.get(finding,
                        "Нарушение правила " + finding + ". Проверьте указанное место.") if tool == "spectral"
                        else "Сработало правило валидатора. Проверьте указанное место.")
                if any(status == "ERROR" for _, _, status in diagnostics):
                    return False
                if any(status == "FAIL" for _, _, status in diagnostics):
                    if result.returncode == 0:
                        report.add(rule, tool, "ERROR", "bundle", "Нарушение обнаружено при нулевом коде выхода.")
                    return False
                if result.returncode != 0:
                    report.add(rule, tool, "ERROR", "bundle", "Ненулевой код без подтверждённых нарушений.")
                    return False
            elif result.returncode not in accept:
                report.add(rule, tool, "FAIL" if result.returncode in fail_codes else "ERROR", "bundle",
                           "Валидатор завершился с кодом " + str(result.returncode) + ".")
                return False
    except (OSError, subprocess.TimeoutExpired, ValueError, KeyError, TypeError, AttributeError, ET.ParseError):
        report.add(rule, tool, "ERROR", "bundle", "Валидатор недоступен, отчёт некорректен или превышен таймаут.")
        return False
    report.add(rule, tool, "PASS", "bundle", "Команда проверки завершилась успешно.")
    return True


def sphinx_check(bundle, directory, report):
    """Sphinx-Needs получает безопасное представление графа, не исходный текст модели."""
    src = directory / "needs"
    src.mkdir()
    (src / "conf.py").write_bytes((ROOT / "sphinx-conf.py").read_bytes())
    policy = policy_for(bundle, strict_load((ROOT / "policy.json").read_text(encoding="utf-8")))
    (src / "policy.json").write_text(json.dumps(policy), encoding="utf-8")
    (src / "stage.json").write_text(json.dumps({"step": bundle["expectedStep"], "presentSteps": [a["stepId"] for a in bundle["artifacts"]] if bundle["schemaVersion"] == "3.0" else None}), encoding="utf-8")
    lines = ["Traceability", "============", ""]
    for artifact in bundle["artifacts"]:
        for node in artifact["nodes"]:
            lines += [".. " + node["kind"].lower() + ":: " + node["id"], "   :id: " + node["id"]]
            if node["links"]:
                lines += ["   :links: " + ", ".join(node["links"])]
            lines += ["", "   Engineering object.", ""]
    (src / "index.rst").write_text("\n".join(lines), encoding="utf-8")
    if run_tool([sys.executable, "-m", "sphinx", "-W", "-b", "html", str(src), str(directory / "needs-out")],
                directory, report, "TRC-SPHINX", "sphinx-needs"):
        try:
            exported = strict_load((directory / "needs-out" / "needs.json").read_text(encoding="utf-8"))
            needs = exported["versions"]["1.0"]["needs"]
            expected = {node["id"]: node for a in bundle["artifacts"] for node in a["nodes"]}
            if set(needs) != set(expected) or any(
                    needs[key]["type"] != node["kind"].lower() or set(needs[key].get("links", [])) != set(node["links"])
                    for key, node in expected.items()):
                raise ValueError()
        except (OSError, ValueError, KeyError, TypeError):
            report.add("TRC-SPHINX-EXPORT", "sphinx-needs", "ERROR", "bundle", "Экспорт графа не совпадает с исходными объектами.")


def architecture_model_check(bundle, report):
    """Проверяет самостоятельную модель и связи её элементов; не утверждает содержательную полноту."""
    split = bundle["schemaVersion"] in ("2.0", "3.0")
    artifact = next((a for a in bundle["artifacts"] if a["stepId"] == ("architecture-model" if split else "architecture")), None)
    if artifact is None:
        return
    try:
        model = strict_load(artifact["files"]["architecture-model.json"])
        if not schema_check(model,"architecture-model.schema.json",report,"architecture-model.json"):
            return
        systems = {s["id"] for s in model["systems"]}
        elements = systems | {s["id"] for s in model["services"]}
        ids = [s["id"] for name in ("systems","services","interfaces") for s in model[name]]
        if len(set(ids))!=len(ids) or any(s["system"] not in systems for s in model["services"]):
            raise ValueError()
        if any(s["from"] not in elements or s["to"] not in elements or s["from"]==s["to"]
               for name in ("interfaces","relationships") for s in model[name]):
            raise ValueError()
        operation_ids=[s["operationId"] for s in model["interfaces"] if "operationId" in s]
        nodes=[n["operationId"] for n in artifact["nodes"] if n["kind"]=="INTERFACE"]
        if len(set(operation_ids))!=len(operation_ids) or (not split and sorted(operation_ids)!=sorted(nodes)):
            raise ValueError()
        report.add("ARCH-MODEL","sdd","PASS","architecture-model.json","Структура и ссылки модели проверены.")
    except (ValueError,TypeError,KeyError):
        report.add("ARCH-MODEL","sdd","FAIL","architecture-model.json","Нарушена целостность модели или связь операций.")


def openapi_check(bundle, directory, report):
    """Сверяет операции со связями архитектуры и запускает Spectral только на локальном JSON."""
    split = bundle["schemaVersion"] in ("2.0", "3.0")
    architecture = next((a for a in bundle["artifacts"] if a["stepId"] == ("api" if split else "architecture")), None)
    if architecture is None:
        return
    change = architecture["apiChange"]
    interfaces = [n for n in architecture["nodes"] if n["kind"] == "INTERFACE"]
    if split:
        try:
            model_artifact = next(a for a in bundle["artifacts"] if a["stepId"] == "architecture-model")
            model = strict_load(model_artifact["files"]["architecture-model.json"])
            model_ids = [i["operationId"] for i in model["interfaces"] if "operationId" in i]
            node_ids = [n["operationId"] for n in interfaces]
            if sorted(model_ids) != sorted(node_ids):
                raise ValueError()
            report.add("API-MODEL-LINK", "sdd", "PASS", "openapi.json", "Операции соответствуют принятой модели.")
        except (ValueError, KeyError, TypeError, StopIteration):
            report.add("API-MODEL-LINK", "sdd", "FAIL", "openapi.json", "Операции API не совпадают с принятой моделью.")
            return
        if bundle["service"] == "calculator" and change != "NEW":
            report.add("API-CLASSIFICATION", "sdd", "FAIL", "api", "Для первого калькулятора требуется новый API.")
            return
    if change == "NONE":
        if interfaces or "openapi.json" in architecture["files"]:
            report.add("API-CLASSIFICATION", "sdd", "FAIL", "architecture", "Нет изменения API, но есть операции или контракт.")
        else:
            report.add("API-CLASSIFICATION", "sdd", "NOT_APPLICABLE", "architecture", "Изменение API не заявлено.")
        return
    try:
        doc = strict_load(architecture["files"]["openapi.json"])
        if not isinstance(doc, dict) or not re.fullmatch(r"3\.[01]\.\d+", doc.get("openapi", "")) or not no_external_refs(doc):
            raise ValueError()
        operations = []
        for path in doc["paths"].values():
            for method, operation in path.items():
                if method in METHODS:
                    operations.append(operation["operationId"])
        ids = [node["operationId"] for node in interfaces]
        if not operations or len(set(operations)) != len(operations) or sorted(operations) != sorted(ids):
            raise ValueError()
    except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
        report.add("API-STRUCTURE", "sdd", "FAIL", "openapi.json", "Некорректный контракт, внешняя ссылка или нет связи операции с архитектурой.")
        return
    spec = directory / "openapi.json"
    spec.write_text(json.dumps(doc, ensure_ascii=False, indent=2), encoding="utf-8")
    run_tool(["/usr/local/bin/spectral", "lint", "--quiet", "--ruleset", str(ROOT / "spectral.yaml"),
              "--fail-severity", "error", "--format", "json", str(spec)], directory, report, "API-SPECTRAL", "spectral", structured=True)
    registry = strict_load((ROOT / "api-baselines.json").read_text(encoding="utf-8"))
    entry = registry["baselines"].get(bundle["service"])
    if change == "NEW":
        if entry is not None or bundle["service"] not in registry["newServices"]:
            report.add("API-BASELINE", "sdd", "ERROR", "openapi.json", "Создание нового API не разрешено реестром.")
        else:
            report.add("API-BASELINE", "sdd", "NOT_APPLICABLE", "openapi.json", "Новый API разрешён реестром.")
    elif entry is None:
        report.add("API-BASELINE", "oasdiff", "NOT_RUN", "openapi.json",
                   "Нет закреплённой базовой редакции существующего API.")
    else:
        baseline = ROOT / "baselines" / entry["file"]
        if not no_external_refs(strict_load(baseline.read_text(encoding="utf-8"))):
            report.add("API-BASELINE", "oasdiff", "ERROR", "openapi.json", "Базовая редакция содержит внешние ссылки.")
        else:
            run_tool(["/usr/local/bin/oasdiff", "breaking", "--fail-on", "ERR", "--format", "json",
                      str(baseline), str(spec)], directory, report, "API-COMPATIBILITY", "oasdiff")


def megalinter_experiment(files, directory, report):
    """MegaLinter запускается на отдельном наборе исходников и доверенной конфигурации.
    В этом профиле не выполняются Java, shell, Maven или плагины из пользовательского пакета.
    """
    sources = {p: c for p, c in files.items() if p.endswith((".java", ".sh"))}
    if not sources:
        return
    workspace = directory / "lint"
    workspace.mkdir()
    for name, content in sources.items():
        path = workspace / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
    linters = []
    if any(p.endswith(".java") for p in sources):
        linters += ["JAVA_CHECKSTYLE", "JAVA_PMD"]
    if any(p.endswith(".sh") for p in sources):
        linters += ["BASH_SHELLCHECK"]
    env = {"PATH": "/usr/local/bin:/usr/bin:/bin", "HOME": str(directory), "LANG": "C.UTF-8",
           "DEFAULT_WORKSPACE": str(workspace), "REPORT_OUTPUT_FOLDER": str(directory / "reports"),
           "ENABLE_LINTERS": ",".join(linters), "VALIDATE_ALL_CODEBASE": "true", "APPLY_FIXES": "none",
           "DISABLE_ERRORS": "false", "FAIL_IF_MISSING_LINTER_IN_FLAVOR": "true", "JSON_REPORTER": "true",
           "SARIF_REPORTER": "true", "GITHUB_STATUS_REPORTER": "false", "GITHUB_COMMENT_REPORTER": "false",
           "FILEIO_REPORTER": "false", "API_REPORTER": "false", "EMAIL_REPORTER": "false",
           "PRINT_ALPACA": "false", "PARALLEL_PROCESS_NUMBER": "1", "JAVA_CHECKSTYLE_CONFIG_FILE": str(ROOT / "checkstyle.xml")}
    if run_tool(["/usr/local/bin/megalinter"], workspace, report, "CODE-MEGALINTER", "megalinter", env):
        # Until exact report contract is accepted, exit 0 alone is insufficient to certify all required linters.
        report.add("CODE-LINTER-EVIDENCE", "megalinter", "NOT_RUN", "bundle",
                   "Требуется подтверждение состава и полноты фактически выполненных линтеров на допущенной версии.")


def lint_files(files, directory, report):
    """Обязательные линтеры вызываются явно, с доверенными конфигурациями.
    MegaLinter проверяется отдельно: общий код 0 не подтверждает полноту набора.
    """
    workspace = directory / "sources"
    workspace.mkdir()
    java, shell = [], []
    for name, content in sorted(files.items()):
        if not name.endswith((".java", ".sh")):
            continue
        target = workspace / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        (java if name.endswith(".java") else shell).append(str(target))
    if java:
        run_tool(["/usr/local/bin/checkstyle", "-c", str(ROOT / "checkstyle.xml"), "-f", "xml", *java],
                 directory, report, "CODE-CHECKSTYLE", "checkstyle", structured=True)
        run_tool(["/usr/local/bin/pmd", "check", "-R", str(ROOT / "pmd.xml"), "-d", str(workspace),
                  "-f", "json", "--no-cache"], directory, report, "CODE-PMD", "pmd", structured=True)
    if shell:
        run_tool(["/usr/local/bin/shellcheck", "--norc", "--format=json", *shell],
                 directory, report, "DEPLOY-SHELLCHECK", "shellcheck", structured=True)


def validate(raw):
    """Обязательные инструменты отсутствуют — ERROR, никогда не PASS."""
    report = Report(raw)
    try:
        bundle = strict_load(raw.decode("utf-8"))
        # JSON-экранирование не должно обходить проверку очевидных закрытых ключей.
        if re.search(r"-----BEGIN [^-\\r\\n]*PRIVATE KEY-----", json.dumps(bundle, ensure_ascii=False)) or "\\u0000" in json.dumps(bundle):
            report.add("SECRET-MATERIAL", "sdd", "FAIL", "bundle", "Обнаружен запрещённый материал.")
            return report.finish()
        policy = strict_load((ROOT / "policy.json").read_text(encoding="utf-8"))
        if not schema_check(bundle, "artifact-bundle.schema.json", report, "bundle"):
            return report.finish()
        valid = True
        for index, artifact in enumerate(bundle["artifacts"]):
            if not schema_check(artifact, "typed-artifact.schema.json", report, "artifact-" + str(index)):
                valid = False
        if not valid:
            return report.finish()
        files = graph(bundle, policy, report)
        if report.failed():
            return report.finish()
        with tempfile.TemporaryDirectory(dir="/work" if Path("/work").is_dir() else None) as temp:
            directory = Path(temp)
            sphinx_check(bundle, directory, report)
            if bundle["schemaVersion"] == "1.0":
                architecture_model_check(bundle, report)
                openapi_check(bundle, directory, report)
                lint_files(files, directory, report)
            else:
                # The prefix is schema/graph checked every time. Specialized tools
                # only check the current artifact; prior receipts remain mandatory.
                step = bundle["expectedStep"]
                if step == "architecture-model":
                    architecture_model_check(bundle, report)
                elif step == "api":
                    openapi_check(bundle, directory, report)
                elif step in ("code", "automated-tests", "deployment"):
                    lint_files(bundle["artifacts"][-1]["files"], directory, report)
    except Exception:
        report.add("VALIDATOR-ERROR", "sdd", "ERROR", "bundle", "Некорректный пакет или внутренняя ошибка проверки.")
    return report.finish()


def main():
    """Строгий отчёт JSON; служебные ошибки не маскируются успешным выходом."""
    if len(sys.argv) == 2 and sys.argv[1] == "--policy-sha256":
        print(policy_digest())
        return 0
    raw = sys.stdin.buffer.read((32 << 20) + 1)
    if len(raw) > (32 << 20):
        return 125
    if len(sys.argv) == 2 and sys.argv[1] == "--megalinter-experiment":
        report_obj = Report(raw)
        bundle = strict_load(raw.decode("utf-8"))
        policy = strict_load((ROOT / "policy.json").read_text(encoding="utf-8"))
        if schema_check(bundle, "artifact-bundle.schema.json", report_obj, "bundle") and all(schema_check(a, "typed-artifact.schema.json", report_obj, "artifact") for a in bundle["artifacts"]):
            files = graph(bundle, policy, report_obj)
            if not report_obj.failed():
                with tempfile.TemporaryDirectory() as temp:
                    megalinter_experiment(files, Path(temp), report_obj)
        report_obj.add("EXPERIMENT", "sdd", "NOT_RUN", "bundle", "Эксперимент не является обязательной приёмкой.")
        report = report_obj.finish()
    else:
        report = validate(raw)
    print(json.dumps(report, ensure_ascii=False, separators=(",", ":")))
    return {"PASS": 0, "FAIL": 1, "ERROR": 2}[report["status"]]


if __name__ == "__main__":
    sys.exit(main())
