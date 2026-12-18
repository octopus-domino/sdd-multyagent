"""Доверенная точка входа образа. Проверяет файлы повторно внутри контейнера."""
import os
from pathlib import Path
import subprocess
import sys
from protocol import MAX_JOB, decode, execution, canonical, WEB_SUITE

WORK = Path("/work")
JAVA = "/usr/bin/java"
JAVAC = "/usr/bin/javac"
MAVEN = "/usr/bin/mvn"


def invoke(args):
    """Запускает только заранее заданный исполняемый файл без shell."""
    env = {"PATH": "/usr/bin:/bin", "HOME": str(WORK), "LANG": "C.UTF-8", "TMPDIR": "/tmp"}
    return subprocess.run(args, cwd=WORK, env=env, stdin=subprocess.DEVNULL, check=False).returncode


def junit_methods(root):
    """Report only exact, unique class/method names. Never export XML or console text."""
    import hashlib
    import re
    import stat
    import xml.etree.ElementTree as ET
    methods = {}
    remaining = 16 << 20
    folder = root / "target/surefire-reports"
    if folder.resolve() != folder:
        return {}
    for path in folder.glob("TEST-*.xml"):
        info = path.lstat()
        if not stat.S_ISREG(info.st_mode) or info.st_size > min(remaining, 2 << 20):
            return {}
        raw = path.read_bytes()
        remaining -= len(raw)
        if b"<!" in raw.replace(b"<![CDATA[", b"") or b"\x00" in raw:
            return {}
        suite = ET.fromstring(raw)
        if suite.tag != "testsuite" or int(suite.get("tests", "-1")) != len(suite.findall("testcase")):
            return {}
        for case in suite.findall("testcase"):
            name = case.get("classname", "") + "#" + case.get("name", "")
            if not re.fullmatch(r"[a-zA-Z_$][a-zA-Z0-9_$.]*#[a-zA-Z_$][a-zA-Z0-9_$]*", name):
                continue
            key = hashlib.sha256(name.encode()).hexdigest()
            if key in methods or len(methods) >= 512:
                return {}
            tags = {child.tag for child in case}
            methods[key] = ("FAIL" if tags.intersection({"failure", "error", "flakyFailure", "flakyError"})
                            else "SKIP" if "skipped" in tags else "PASS" if tags <= {"system-out", "system-err"} else "UNKNOWN")
    return methods


# Optional, immutable offline tools installed by the image builder. Never use job-supplied jars.
AGENT = Path("/opt/sdd/jacoco/agent.jar")
CLI = Path("/opt/sdd/jacoco/cli.jar")


def coverage_counts(csv_file):
    import csv
    import stat
    counters = ("LINE", "BRANCH", "INSTRUCTION", "METHOD")
    values = {k + "_" + side: 0 for k in counters for side in ("MISSED", "COVERED")}
    info = csv_file.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_size > 4194304:
        return {}
    with csv_file.open(encoding="utf-8-sig", newline="") as stream:
        rows = csv.DictReader(stream)
        if not rows.fieldnames or len(set(rows.fieldnames)) != len(rows.fieldnames) or not values.keys() <= set(rows.fieldnames):
            return {}
        seen = set()
        for row in rows:
            identity = (row["PACKAGE"], row["CLASS"])
            if not identity[1] or identity in seen or None in row:
                return {}
            seen.add(identity)
            for key in values:
                n = row[key]
                if not n or not n.isascii() or not n.isdigit() or len(n) > 9:
                    return {}
                values[key] += int(n)
                if values[key] > 999999999:
                    return {}
    return values if sum(values.values()) else {}


def measure(root):
    data = root / "sdd.exec"
    classes = root / "target/classes"
    if not CLI.is_file() or not AGENT.is_file() or not data.is_file() or not classes.is_dir():
        return {}
    if data.resolve() != data or classes.resolve() != classes or data.stat().st_size > 16777216:
        return {}
    if any(p.is_symlink() for p in classes.rglob("*")):
        return {}
    import tempfile
    with tempfile.TemporaryDirectory(dir=root) as folder:
        report = Path(folder) / "coverage.csv"
        command = [JAVA, "-Xmx96m", "-jar", str(CLI), "report", str(data), "--classfiles", str(classes),
                   "--csv", str(report), "--quiet"]
        run = subprocess.run(command, cwd=root, env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"},
                             stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=6)
        return coverage_counts(report) if run.returncode == 0 else {}


def emit_tests(code):
    try:
        cases = junit_methods(WORK)
    except Exception:
        cases = {}
    try:
        counters = measure(WORK) if code == 0 else {}
    except Exception:  # measurements must never replace a test result
        counters = {}
    if counters:
        print("\nSDD-JUNIT/2 " + canonical({"methods": cases, "coverage": counters}).decode("ascii"), flush=True)
    else:
        print("\nSDD-JUNIT/1 " + canonical(cases).decode("ascii"), flush=True)
    return code


def main():
    """Создаёт новый набор файлов в tmpfs, компилирует и выполняет проверку."""
    raw = sys.stdin.buffer.read(MAX_JOB + 1)
    if len(raw) > MAX_JOB:
        return 2
    job = execution(decode(raw))
    if job["profile"] == "artifact-verify":
        # Отдельный доверенный образ. Передаём только JSON; никогда не исполняем его исходники.
        env = {"PATH": "/usr/local/bin:/usr/bin:/bin", "HOME": str(WORK), "LANG": "C.UTF-8", "TMPDIR": "/tmp"}
        return subprocess.run(["/usr/bin/python3", "/opt/sdd/validation/validator.py"], cwd=WORK,
                              input=job["files"]["bundle.json"].encode("utf-8"), env=env, check=False).returncode
    for relative, content in sorted(job["files"].items()):
        path = WORK / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("xb") as file:
            file.write(content.encode("utf-8"))
    # The validation-only image returns above and has its own pinned policy.
    import tool_registry
    tools = tool_registry.load()
    def checks(phase):
        return tool_registry.execute(tools, phase, WORK, job["snapshotSha256"], job["files"])
    status = checks("source")
    if status:
        return status
    if job["profile"] == "java-verify":
        classes = WORK / "classes"
        classes.mkdir()
        sources = [str(WORK / name) for name in sorted(job["files"])]
        code = invoke([JAVAC, "-proc:none", "-encoding", "UTF-8", "-d", str(classes), *sources])
        if code:
            return code
        return checks("compiled") or invoke([JAVA, "-ea", "-cp", str(classes), "PilotTest"])
    # Кеш зависимостей подготовлен в утверждённом образе. Сеть и загрузка запрещены.
    # Each job owns a container and a single Maven invocation. The dependency
    # cache is immutable, so cross-process file locking is unnecessary. Retain
    # read/write locks inside the Maven JVM instead of opening a file per artifact.
    # Do not use the noop lock factory or relax the container's descriptor limit.
    extra = []
    if AGENT.is_file() and CLI.is_file():
        extra = ["-DargLine=-javaagent:/opt/sdd/jacoco/agent.jar=destfile=/work/sdd.exec,append=true,output=file"]
    code = invoke([MAVEN, *extra, "-o", "-B", "-ntp", "-e", "-Dmaven.repo.local=/opt/maven-repo",
                   "-Daether.syncContext.named.factory=rwlock-local",
                   "-Daether.syncContext.named.nameMapper=gav",
                   "-DfailIfNoTests=true", "-DskipTests=false", "-Dmaven.test.skip=false", "verify"])

    code = code or checks("compiled")
    if code or WEB_SUITE not in job["files"]:
        return emit_tests(code)
    env = {"PATH": "/usr/bin:/bin", "HOME": "/work", "LANG": "C.UTF-8", "TMPDIR": "/tmp",
           "PLAYWRIGHT_BROWSERS_PATH": "/opt/browsers"}
    code = subprocess.run(["/opt/ui/bin/python", "-B", "/opt/sdd/browser.py"], cwd=WORK,
                          input=canonical(job["files"]), env=env, check=False).returncode
    return emit_tests(code or checks("web"))


if __name__ == "__main__":
    # Ошибка валидации/среды не выдаёт ложный положительный результат.
    try:
        sys.exit(main())
    except Exception:
        sys.exit(125)
