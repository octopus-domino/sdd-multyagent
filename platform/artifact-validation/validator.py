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

ROOT = Path(__file__).resolve().parent
POLICY_FILES = ("typed-artifact.schema.json", "artifact-bundle.schema.json", "validation-report.schema.json",
                "policy.json", "spectral.yaml", "checkstyle.xml", "pmd.xml", "api-baselines.json", "sphinx-conf.py", "validator.py")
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
            report.add("SCHEMA-" + str(error.validator), "jsonschema", "FAIL", location,
                       "Нарушена схема: " + str(error.validator))
        return False
    report.add("SCHEMA", "jsonschema", "PASS", location, "Структура соответствует схеме.")
    return True


def safe_path(name):
    """Только обычные относительные пути; исключает конфиги валидаторов и скрытые имена."""
    return len(name) <= 160 and all(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,79}", part)
                                    for part in name.split("/"))


def graph(bundle, policy, report):
    """Проверяет принадлежность узлов заданию, существование ID, порядок, покрытие и файлы."""
    steps = list(policy["steps"])
    expected = bundle["expectedStep"]
    order = steps[:steps.index(expected) + 1]
    if not bundle["architectureReviewRequired"] and "architecture-review" in order:
        order.remove("architecture-review")
    artifacts = bundle["artifacts"]
    if [a["stepId"] for a in artifacts] != order:
        report.add("TRC-ORDER", "sdd", "FAIL", "bundle", "Набор и порядок заданий не совпадают с графом.")
        return {}
    nodes, files = {}, {}
    for artifact in artifacts:
        step = artifact["stepId"]
        kinds = {n["kind"] for n in artifact["nodes"]}
        if not kinds.issubset(policy["steps"][step]) or not set(policy["requiredKinds"][step]).issubset(kinds):
            report.add("TRC-KIND", "sdd", "FAIL", step, "Не хватает обязательного типа или присутствует недопустимый тип.")
        if step != "architecture" and artifact["apiChange"] != "NONE":
            report.add("API-SCOPE", "sdd", "FAIL", step, "Классификация API допустима только у архитектора.")
        for path, content in artifact["files"].items():
            allowed = (step == "architecture" and path == "openapi.json"
                       or step == "code" and path.startswith("src/main/java/") and path.endswith(".java")
                       or step == "automated-tests" and path.startswith("src/test/java/") and path.endswith(".java")
                       or step == "deployment" and path.startswith("deploy/") and path.endswith(".sh"))
            if not safe_path(path) or not allowed or path.casefold() in {p.casefold() for p in files}:
                report.add("FILE-POLICY", "sdd", "FAIL", step, "Недопустимый или повторный путь файла.")
            else:
                files[path] = content
        for node in artifact["nodes"]:
            if node["id"] in nodes:
                report.add("TRC-DUPLICATE", "sdd", "FAIL", step, "Повтор идентификатора: " + node["id"])
            nodes[node["id"]] = node
            if node["kind"] in ("IMPLEMENTATION", "AUTOTEST", "DEPLOYMENT"):
                if node.get("file") not in artifact["files"]:
                    report.add("TRC-FILE", "sdd", "FAIL", node["id"], "Нет собственного файла для узла.")
            if node["kind"] == "INTERFACE" and not node.get("operationId"):
                report.add("API-OPERATION", "sdd", "FAIL", node["id"], "Не указан operationId.")
        if step in ("code", "automated-tests", "deployment") and not artifact["files"]:
            report.add("FILE-REQUIRED", "sdd", "FAIL", step, "Нет обязательных исходных файлов.")
        for path in artifact["files"]:
            if step in ("code", "automated-tests", "deployment") and not any(n.get("file") == path for n in artifact["nodes"]):
                report.add("TRC-FILE", "sdd", "FAIL", step, "Файл не связан с инженерным объектом.")
    for node in nodes.values():
        linked = [nodes[x] for x in node["links"] if x in nodes]
        if len(linked) != len(node["links"]) or node["id"] in node["links"]:
            report.add("TRC-DANGLING", "sdd", "FAIL", node["id"], "Отсутствующая или циклическая ссылка на себя.")
        required = policy["requiredTargetKinds"].get(node["kind"], [])
        if any(not any(t["kind"] == kind for t in linked) for kind in required):
            report.add("TRC-TARGET", "sdd", "FAIL", node["id"], "Отсутствует связь с обязательным типом.")
        if node["kind"] == "REVIEW" and not linked:
            report.add("TRC-REVIEW", "sdd", "FAIL", node["id"], "Ревью не связано с проверяемым объектом.")
    for rule in policy["coverage"]:
        if rule["at"] not in order:
            continue
        for target in nodes.values():
            if target["kind"] == rule["target"] and not any(
                    n["kind"] == rule["source"] and target["id"] in n["links"] for n in nodes.values()):
                report.add("TRC-COVERAGE", "sdd", "FAIL", target["id"], "Нет покрытия объектом " + rule["source"])
    if not report.failed():
        report.add("TRC-GRAPH", "sdd", "PASS", "bundle", "Идентификаторы, ссылки и обязательное покрытие проверены.")
    return files


def no_external_refs(value):
    """Запрещает внешние и файловые ссылки в спецификации; разрешены только локальные указатели."""
    if isinstance(value, dict):
        for key, item in value.items():
            if key in ("$ref", "$dynamicRef") and (not isinstance(item, str) or not item.startswith("#/")):
                return False
            if key in ("$id", "$schema", "$dynamicAnchor", "operationRef", "externalValue"):
                return False
            if not no_external_refs(item):
                return False
    if isinstance(value, list):
        return all(no_external_refs(item) for item in value)
    return True


def run_tool(args, cwd, report, rule, tool, env=None, accept=(0,)):
    """Фиксированный argv, без shell; вывод не передаётся модели, время ограничено."""
    try:
        with tempfile.TemporaryFile(dir=cwd) as output:
            result = subprocess.run(args, cwd=cwd, stdin=subprocess.DEVNULL, stdout=output,
                                    stderr=subprocess.STDOUT, env=env, timeout=40, check=False)
            if output.tell() > 2 * 1024 * 1024:
                report.add(rule, tool, "ERROR", "bundle", "Вывод валидатора превышает предел.")
                return False
        if result.returncode not in accept:
            report.add(rule, tool, "FAIL" if result.returncode == 1 else "ERROR", "bundle",
                       "Валидатор завершился с кодом " + str(result.returncode) + ".")
            return False
    except (OSError, subprocess.TimeoutExpired):
        report.add(rule, tool, "ERROR", "bundle", "Валидатор недоступен или превышен таймаут.")
        return False
    report.add(rule, tool, "PASS", "bundle", "Команда проверки завершилась успешно.")
    return True


def sphinx_check(bundle, directory, report):
    """Sphinx-Needs получает безопасное представление графа, не исходный текст модели."""
    src = directory / "needs"
    src.mkdir()
    for source, target in (("sphinx-conf.py", "conf.py"), ("policy.json", "policy.json")):
        (src / target).write_bytes((ROOT / source).read_bytes())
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
        if not (directory / "needs-out" / "needs.json").is_file():
            report.add("TRC-SPHINX-EXPORT", "sphinx-needs", "ERROR", "bundle", "Нет ожидаемого экспорта графа.")


def openapi_check(bundle, directory, report):
    """Сверяет операции со связями архитектуры и запускает Spectral только на локальном JSON."""
    architecture = next((a for a in bundle["artifacts"] if a["stepId"] == "architecture"), None)
    if architecture is None:
        return
    change = architecture["apiChange"]
    interfaces = [n for n in architecture["nodes"] if n["kind"] == "INTERFACE"]
    if change == "NONE":
        if interfaces or architecture["files"]:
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
    spec.write_text(json.dumps(doc, ensure_ascii=False), encoding="utf-8")
    run_tool(["/usr/local/bin/spectral", "lint", "--ruleset", str(ROOT / "spectral.yaml"),
              "--fail-severity", "error", str(spec)], directory, report, "API-SPECTRAL", "spectral")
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
        run_tool(["/usr/local/bin/checkstyle", "-c", str(ROOT / "checkstyle.xml"), *java],
                 directory, report, "CODE-CHECKSTYLE", "checkstyle")
        run_tool(["/usr/local/bin/pmd", "check", "-R", str(ROOT / "pmd.xml"), "-d", str(workspace),
                  "-f", "json", "--no-cache"], directory, report, "CODE-PMD", "pmd")
    if shell:
        run_tool(["/usr/local/bin/shellcheck", "--norc", "--format=json", *shell],
                 directory, report, "DEPLOY-SHELLCHECK", "shellcheck")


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
            openapi_check(bundle, directory, report)
            lint_files(files, directory, report)
    except Exception:
        report.add("VALIDATOR-ERROR", "sdd", "ERROR", "bundle", "Некорректный пакет или внутренняя ошибка проверки.")
    return report.finish()


def main():
    """Строгий отчёт JSON; служебные ошибки не маскируются успешным выходом."""
    if len(sys.argv) == 2 and sys.argv[1] == "--policy-sha256":
        print(policy_digest())
        return 0
    raw = sys.stdin.buffer.read(160001)
    if len(raw) > 160000:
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
