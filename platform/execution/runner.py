"""Доверенная точка входа образа. Проверяет файлы повторно внутри контейнера."""
import os
from pathlib import Path
import subprocess
import sys
from protocol import MAX_BODY, decode, execution, canonical, WEB_SUITE

WORK = Path("/work")
JAVA = "/usr/bin/java"
JAVAC = "/usr/bin/javac"
MAVEN = "/usr/bin/mvn"


def invoke(args):
    """Запускает только заранее заданный исполняемый файл без shell."""
    env = {"PATH": "/usr/bin:/bin", "HOME": str(WORK), "LANG": "C.UTF-8", "TMPDIR": "/tmp"}
    return subprocess.run(args, cwd=WORK, env=env, stdin=subprocess.DEVNULL, check=False).returncode


def main():
    """Создаёт новый набор файлов в tmpfs, компилирует и выполняет проверку."""
    raw = sys.stdin.buffer.read(MAX_BODY + 1)
    if len(raw) > MAX_BODY:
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
    if job["profile"] == "java-verify":
        classes = WORK / "classes"
        classes.mkdir()
        sources = [str(WORK / name) for name in sorted(job["files"])]
        code = invoke([JAVAC, "-proc:none", "-encoding", "UTF-8", "-d", str(classes), *sources])
        if code:
            return code
        return invoke([JAVA, "-ea", "-cp", str(classes), "PilotTest"])
    # Кеш зависимостей подготовлен в утверждённом образе. Сеть и загрузка запрещены.
    # Each job owns a container and a single Maven invocation. The dependency
    # cache is immutable, so cross-process file locking is unnecessary. Retain
    # read/write locks inside the Maven JVM instead of opening a file per artifact.
    # Do not use the noop lock factory or relax the container's descriptor limit.
    code = invoke([MAVEN, "-o", "-B", "-ntp", "-e", "-Dmaven.repo.local=/opt/maven-repo",
                   "-Daether.syncContext.named.factory=rwlock-local",
                   "-Daether.syncContext.named.nameMapper=gav",
                   "-DfailIfNoTests=true", "-DskipTests=false", "-Dmaven.test.skip=false", "verify"])

    if code or WEB_SUITE not in job["files"]:
        return code
    env = {"PATH": "/usr/bin:/bin", "HOME": "/work", "LANG": "C.UTF-8", "TMPDIR": "/tmp",
           "PLAYWRIGHT_BROWSERS_PATH": "/opt/browsers"}
    return subprocess.run(["/opt/ui/bin/python", "-B", "/opt/sdd/browser.py"], cwd=WORK,
                          input=canonical(job["files"]), env=env, check=False).returncode


if __name__ == "__main__":
    # Ошибка валидации/среды не выдаёт ложный положительный результат.
    try:
        sys.exit(main())
    except Exception:
        sys.exit(125)
