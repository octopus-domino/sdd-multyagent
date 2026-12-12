"""Минимальные правила границ и трассировки для типизированного пакета."""
import re


def safe_path(name):
    """Только обычные относительные пути; исключает конфиги валидаторов и скрытые имена."""
    return len(name) <= 160 and all(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,79}", part)
                                    for part in name.split("/"))


def policy_for(bundle, policy):
    """Legacy fixtures remain verifiable; new processes use independent artifact steps."""
    if bundle.get("schemaVersion") == "1.0" and "legacySteps" in policy:
        return {**policy, "steps": policy["legacySteps"], "requiredKinds": policy["legacyRequiredKinds"]}
    return policy


def graph(bundle, policy, report):
    """Проверяет принадлежность узлов заданию, существование ID, порядок, покрытие и файлы."""
    policy = policy_for(bundle, policy)
    flexible = bundle.get("schemaVersion") == "3.0"
    split = bundle.get("schemaVersion") in ("2.0", "3.0")
    steps = list(policy["steps"])
    expected = bundle["expectedStep"]
    if expected not in steps:
        report.add("TRC-STEP", "sdd", "FAIL", "bundle", "Шаг отсутствует в редакции графа.")
        return {}
    artifacts = bundle["artifacts"]
    if flexible:
        # The sequence is the actual dependency snapshot supplied by the server.
        # It is not a business workflow. Required target kinds and coverage still apply.
        order = [a["stepId"] for a in artifacts]
        if (not order or order[-1] != expected or len(order) != len(set(order))
                or any(step not in steps for step in order)
                or ("architecture-review" in order and not bundle["architectureReviewRequired"])):
            report.add("TRC-ORDER", "sdd", "FAIL", "bundle", "Неверный набор редакций зависимостей.")
            return {}
    else:
        order = steps[:steps.index(expected) + 1]
        if not bundle["architectureReviewRequired"] and "architecture-review" in order:
            order.remove("architecture-review")
        if [a["stepId"] for a in artifacts] != order:
            report.add("TRC-ORDER", "sdd", "FAIL", "bundle", "Набор и порядок заданий не совпадают с графом.")
            return {}
    nodes, files, positions = {}, {}, {}
    for artifact in artifacts:
        step = artifact["stepId"]
        kinds = {n["kind"] for n in artifact["nodes"]}
        if not kinds.issubset(policy["steps"][step]) or not set(policy["requiredKinds"][step]).issubset(kinds):
            report.add("TRC-KIND", "sdd", "FAIL", step, "Не хватает обязательного типа или присутствует недопустимый тип.")
        api_step = "api" if split else "architecture"
        if split and step == "api":
            change = artifact["apiChange"]
            required = {"REVIEW"} if change == "NONE" else {"INTERFACE"}
            if kinds != required or (change == "NONE" and artifact["files"]) or (change != "NONE" and set(artifact["files"]) != {"openapi.json"}):
                report.add("API-SCOPE", "sdd", "FAIL", step, "API требует самостоятельного контракта или явного решения NONE.")
        if step != api_step and artifact["apiChange"] != "NONE":
            report.add("API-SCOPE", "sdd", "FAIL", step, "Классификация API допустима только у архитектора.")
        for path, content in artifact["files"].items():
            allowed = ((not split and step == "architecture" and path in ("openapi.json", "architecture-model.json"))
                       or (split and step == "architecture-model" and path == "architecture-model.json")
                       or (split and step == "api" and path == "openapi.json")
                       or step == "code" and path.startswith("src/main/java/") and path.endswith(".java")
                       or step == "automated-tests" and path.startswith("src/test/java/") and path.endswith(".java")
                       or flexible and step == "code" and path.startswith("src/main/resources/static/") and path.endswith((".html", ".css", ".js"))
                       or flexible and step == "automated-tests" and path == "src/test/browser/ui.json"
                       or step == "deployment" and path.startswith("deploy/") and path.endswith(".sh"))
            if not safe_path(path) or not allowed or path.casefold() in {p.casefold() for p in files}:
                report.add("FILE-POLICY", "sdd", "FAIL", step, "Недопустимый или повторный путь файла.")
            else:
                files[path] = content
        if flexible and step in ("code", "automated-tests"):
            ui = any(p.startswith("src/main/resources/static/") for p in files)
            if ui and "src/main/resources/static/index.html" not in files:
                report.add("UI-ENTRY", "sdd", "FAIL", step, "Для UI требуется index.html.")
            if step == "automated-tests" and ui != ("src/test/browser/ui.json" in files):
                report.add("UI-TEST", "sdd", "FAIL", step, "Для UI требуется src/test/browser/ui.json вместе с тестами Java.")
            if step == "automated-tests" and "src/test/browser/ui.json" in files:
                from protocol import browser_cases, Rejected
                try:
                    browser_cases(files["src/test/browser/ui.json"])
                except Rejected:
                    report.add("UI-SUITE", "sdd", "FAIL", step, "Проверь cases, действия и ожидаемый результат каждого сценария UI.")
            if not any(p.endswith(".java") for p in artifact["files"]):
                report.add("JAVA-REQUIRED", "sdd", "FAIL", step, "Сохрани Java-код и тесты JUnit на соответствующих этапах.")
        for node in artifact["nodes"]:
            if flexible and step == "implementation-plan" and node["kind"] == "TASK":
                if not node.get("role") or not node.get("artifactType") or node["artifactType"] in ("requirements", "implementation-plan"):
                    report.add("TASK-ROLE", "sdd", "FAIL", node["id"], "Задаче декомпозиции нужны роль и тип результата.")
            elif "role" in node or "artifactType" in node:
                report.add("TASK-ROLE", "sdd", "FAIL", node["id"], "Метаданные назначения допустимы только для декомпозиции BPMN 3.0.")
            if node["id"] in nodes:
                report.add("TRC-DUPLICATE", "sdd", "FAIL", step, "Повтор идентификатора: " + node["id"])
            nodes[node["id"]] = node
            positions[node["id"]] = order.index(step)
            if node["kind"] in ("IMPLEMENTATION", "AUTOTEST", "DEPLOYMENT"):
                if node.get("file") not in artifact["files"]:
                    report.add("TRC-FILE", "sdd", "FAIL", node["id"], "Нет собственного файла для узла.")
            if node["kind"] == "ARCH_MODEL" and (node.get("file")!="architecture-model.json" or "architecture-model.json" not in artifact["files"]):
                report.add("ARCH-MODEL-FILE","sdd","FAIL",node["id"],"Не указан самостоятельный файл архитектурной модели.")
            if node["kind"] == "INTERFACE" and not node.get("operationId"):
                report.add("API-OPERATION", "sdd", "FAIL", node["id"], "Не указан operationId.")
        if split and step == "architecture-model" and set(artifact["files"]) != {"architecture-model.json"}:
            report.add("ARCH-MODEL-FILE", "sdd", "FAIL", step, "Нужен ровно один файл модели.")
        if step in ("code", "automated-tests", "deployment") and not artifact["files"]:
            report.add("FILE-REQUIRED", "sdd", "FAIL", step, "Нет обязательных исходных файлов.")
        for path in artifact["files"]:
            if step in ("code", "automated-tests", "deployment") and not any(n.get("file") == path for n in artifact["nodes"]):
                report.add("TRC-FILE", "sdd", "FAIL", step, "Файл не связан с инженерным объектом.")
    for node in nodes.values():
        linked = [nodes[x] for x in node["links"] if x in nodes]
        if len(linked) != len(node["links"]) or node["id"] in node["links"]:
            report.add("TRC-DANGLING", "sdd", "FAIL", node["id"], "Отсутствующая или циклическая ссылка на себя.")
        if any(positions[t["id"]] > positions[node["id"]] for t in linked):
            report.add("TRC-FORWARD", "sdd", "FAIL", node["id"], "Ссылка на более позднее задание.")
        required = policy["requiredTargetKinds"].get(node["kind"], [])
        if any(not any(t["kind"] == kind for t in linked) for kind in required):
            report.add("TRC-TARGET", "sdd", "FAIL", node["id"], "Отсутствует связь с обязательным типом.")
        if split and "api" in order and node["kind"] == "REVIEW" and positions[node["id"]] == order.index("api"):
            if not {"ADR", "ARCH_MODEL"}.issubset({t["kind"] for t in linked}):
                report.add("API-NONE-LINK", "sdd", "FAIL", node["id"], "Решение NONE требует ссылок на ADR и модель.")
        if node["kind"] == "REVIEW" and not linked:
            report.add("TRC-REVIEW", "sdd", "FAIL", node["id"], "Ревью не связано с проверяемым объектом.")
    # Проверка циклов без рекурсии: топологически удаляем узлы без зависимостей.
    remaining = {node["id"]: set(node["links"]) & nodes.keys() for node in nodes.values()}
    while remaining:
        roots = {key for key, links in remaining.items() if not links}
        if not roots:
            report.add("TRC-CYCLE", "sdd", "FAIL", "bundle", "Граф содержит цикл зависимостей.")
            break
        remaining = {key: links - roots for key, links in remaining.items() if key not in roots}
    for path in files:
        if any(path.casefold().startswith(other.casefold() + "/") for other in files):
            report.add("FILE-COLLISION", "sdd", "FAIL", "bundle", "Путь файла пересекается с каталогом.")
            break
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
