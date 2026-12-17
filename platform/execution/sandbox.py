"""Sandbox: выделенный rootless Podman-исполнитель. Только локальные вызовы от Tool Gateway."""
import hashlib
import json
import os
import re
import selectors
import subprocess
import sys
import time
from snapshots import Snapshots
from protocol import Handler, LocalServer, Rejected, canonical, decode, digest, execution, secret, validation_report

PODMAN = "/usr/bin/podman"
OUTPUT_LIMIT = 65536
CONTAINER_SECONDS = 60
HOST_SECONDS = 75


def environment():
    """Передаёт Podman только необходимые системные переменные, не токены приложения."""
    allowed = ("HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS", "USER", "LOGNAME")
    return {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8",
            **{name: os.environ[name] for name in allowed if name in os.environ}}


def command(image, name, validation=False):
    """Фиксированная команда. Нет bind mounts, устройств, сокетов и сети."""
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", image) or not re.fullmatch(r"sdd-[0-9a-f]{32}", name):
        raise ValueError("Invalid trusted configuration")
    return [PODMAN, "--remote=false", "run", "--rm", "--name", name, "--pull=never", "--network=none",
            "--pid=private", "--ipc=private", "--uts=private", "--userns=keep-id:uid=10001,gid=10001",
            "--user=10001:10001", "--cap-drop=ALL", "--security-opt=no-new-privileges",
            "--read-only", "--read-only-tmpfs=false", "--image-volume=ignore", "--unsetenv-all", "--tmpfs=/work:rw,nosuid,nodev,size=256m,mode=1777",
            "--tmpfs=/tmp:rw,nosuid,nodev,noexec,size=64m,mode=1777", "--workdir=/work",
            "--env=HOME=/work", "--http-proxy=false", "--memory=1536m" if validation else "--memory=768m",
            "--memory-swap=1536m" if validation else "--memory-swap=768m",
            "--cpus=1", "--pids-limit=128", "--ulimit=nofile=256:256", "--timeout=180" if validation else "--timeout=60",
            "--log-driver=none", "--entrypoint=/usr/bin/python3", "-i", image, "/opt/sdd/runner.py"]


def check_host(image):
    """Отказывает при отсутствии rootless, cgroups v2, seccomp или локального образа."""
    if sys.platform != "linux" or os.geteuid() == 0:
        raise RuntimeError("Dedicated non-root Linux account required")
    command(image, "sdd-" + "0" * 32)
    info = subprocess.run([PODMAN, "--remote=false", "info", "--format=json"], env=environment(),
                          stdin=subprocess.DEVNULL, capture_output=True, timeout=15, check=True)
    host = json.loads(info.stdout)["host"]
    security = host["security"]
    if not security.get("rootless") or not security.get("seccompEnabled") or host.get("cgroupVersion") != "v2":
        raise RuntimeError("Rootless Podman, seccomp and cgroups v2 required")
    if not {"cpu", "memory", "pids"}.issubset(set(host.get("cgroupControllers", []))):
        raise RuntimeError("Required delegated cgroup controllers missing")
    result = subprocess.run([PODMAN, "--remote=false", "image", "inspect", "--format={{.Id}}", image],
                            env=environment(), stdin=subprocess.DEVNULL, capture_output=True,
                            timeout=15, check=True)
    actual = result.stdout.decode().strip()
    if actual not in (image, image.removeprefix("sha256:")):
        raise RuntimeError("Image identity mismatch")


def bounded_process(args, payload, seconds=HOST_SECONDS, limit=OUTPUT_LIMIT):
    """Читает и пишет неблокирующие каналы; ограничивает память, вывод и время.
    При неопределённом исходе результат не считается успешным.
    """
    deadline = time.monotonic() + seconds
    process = subprocess.Popen(args, env=environment(), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT, close_fds=True)
    output = bytearray()
    sent = 0
    reason = None
    try:
        with selectors.DefaultSelector() as selector:
            for stream, event in ((process.stdin, selectors.EVENT_WRITE), (process.stdout, selectors.EVENT_READ)):
                os.set_blocking(stream.fileno(), False)
                selector.register(stream, event)
            while selector.get_map():
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    reason = "timeout"
                    break
                events = selector.select(min(remaining, 0.5))
                for key, event in events:
                    if event == selectors.EVENT_WRITE:
                        try:
                            sent += os.write(key.fd, payload[sent:sent + 8192])
                        except BrokenPipeError:
                            reason = "input-rejected"
                            break
                        if sent == len(payload):
                            selector.unregister(key.fileobj)
                            key.fileobj.close()
                    else:
                        part = os.read(key.fd, 8192)
                        if not part:
                            selector.unregister(key.fileobj)
                            key.fileobj.close()
                        elif len(output) + len(part) > limit:
                            output.extend(part[:limit - len(output)])
                            reason = "output-limit"
                            break
                        else:
                            output.extend(part)
                if reason:
                    break
        if reason is None:
            try:
                code = process.wait(timeout=max(0.01, deadline - time.monotonic()))
            except subprocess.TimeoutExpired:
                reason, code = "timeout", None
        else:
            code = None
        return code, reason, bytes(output)
    finally:
        if process.poll() is None:
            process.kill()
            process.wait(timeout=5)
        for stream in (process.stdin, process.stdout):
            if not stream.closed:
                stream.close()


def observation(output):
    """Only parse an exact final frame. A diagnostic never grants a PASS."""
    prefix = b"SDD-JUNIT/"
    lines = output.splitlines()
    if not lines or output.count(prefix) != 1 or not lines[-1].startswith(prefix):
        return None
    version, _, raw = lines[-1].partition(b" ")
    if len(raw) > 40960:
        return None
    try:
        data = decode(raw)
        if version == prefix + b"1":
            methods, counts = data, {}
        elif version == prefix + b"2" and set(data) == {"methods", "coverage"}:
            methods, counts = data["methods"], data["coverage"]
            keys = {k+"_"+s for k in ("LINE", "BRANCH", "INSTRUCTION", "METHOD") for s in ("COVERED", "MISSED")}
            if not isinstance(counts, dict) or set(counts) != keys or not all(
                    type(v) is int and 0 <= v < 1000000000 for v in counts.values()):
                return None
        else:
            return None
        if isinstance(methods, dict) and len(methods) <= 512 and all(
                re.fullmatch("[0-9a-f]{64}", k) and v in ("PASS", "FAIL", "SKIP", "UNKNOWN")
                for k, v in methods.items()):
            return methods, counts
    except (ValueError, TypeError, Rejected):
        pass
    return None


def reported_methods(output):
    return (observation(output) or ({}, {}))[0]


def output_within_limit(output):
    if len(output) <= OUTPUT_LIMIT:
        return True
    console, marker, payload = output.rpartition(b"\nSDD-JUNIT/")
    return bool(marker and len(console) <= OUTPUT_LIMIT and len(payload) <= 40960
                and observation(output) is not None)


class Sandbox:
    """Изолированный исполнитель с отказом при неизвестном состоянии очистки."""

    def __init__(self, image, validation_image):
        check_host(image)
        check_host(validation_image)
        if image == validation_image:
            raise RuntimeError("Separate validation image required")
        self.image = image
        self.validation_image = validation_image
        self.healthy = True

    def execute(self, payload):
        """Выполняет только фиксированный профиль; вход передаётся по stdin."""
        if not self.healthy:
            raise Rejected(503, "sandbox-quarantined")
        execution(payload)
        validation = payload["profile"] == "artifact-verify"
        image = self.validation_image if validation else self.image
        name = "sdd-" + payload["requestId"].replace("-", "")
        # Уникальное имя и отсутствие повторов предотвращают параллельное исполнение той же попытки.
        self.healthy = False
        started = time.monotonic()
        result = None
        try:
            code, reason, output = bounded_process(command(image, name, validation), canonical(payload), 195 if validation else HOST_SECONDS,
                                                    OUTPUT_LIMIT + (40960 if payload["profile"] == "maven-verify" else 0))
            # Only one valid final observation may use the separate bounded allowance.
            if not output_within_limit(output):
                reason = reason or "output-limit"
            output_hash, output_bytes = hashlib.sha256(output).hexdigest(), len(output)
            if reason:
                status = "ERROR"
            elif code == 0:
                status = "PASS"
            elif code in (125, 126, 127) or code is None or code < 0:
                status, reason = "ERROR", "runtime-failed"
            else:
                status, reason = "FAIL", "command-failed"
            result = dict(status=status, exitCode=code, reason=reason, outputSha256=output_hash,
                          outputBytes=output_bytes, imageId=image, inputSha256=digest(payload),
                          durationMs=int((time.monotonic() - started) * 1000))
            if payload["profile"] == "maven-verify" and status in ("PASS", "FAIL"):
                methods, counts = observation(output) or ({}, {})
                if counts and status == "PASS":
                    result["coverage"] = counts
                if methods:
                    result["testMethods"] = methods
            if validation:
                # Только доверенный профиль валидации может вернуть структурированный отчёт.
                result["validationReport"] = None
                if reason in (None, "command-failed") and code in (0, 1, 2):
                    try:
                        report = validation_report(decode(output), payload)
                        if code != {"PASS": 0, "FAIL": 1, "ERROR": 2}[report["status"]]:
                            raise ValueError()
                        result["validationReport"] = report
                        result["status"] = report["status"]
                        result["reason"] = None if code == 0 else "validation-failed"
                    except (Rejected, ValueError, TypeError):
                        result["status"], result["reason"] = "ERROR", "validation-report-invalid"
                else:
                    result["status"], result["reason"] = "ERROR", "validation-report-unconfirmed"
        finally:
            # При таймауте клиент Podman может завершиться раньше контейнера.
            # Даже после успешного --rm выполняем явную проверяемую очистку.
            try:
                cleanup = subprocess.run([PODMAN, "--remote=false", "rm", "-f", "--ignore", name], env=environment(),
                                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                         stderr=subprocess.DEVNULL, timeout=15)
                self.healthy = cleanup.returncode == 0
            except (OSError, subprocess.TimeoutExpired):
                self.healthy = False
        if not self.healthy or result is None:
            raise Rejected(503, "sandbox-cleanup-unconfirmed")
        return result


def main():
    """Запускает один исполнитель; прямые клиентские и агентные вызовы запрещены."""
    token = secret("SDD_SANDBOX_TOKEN")
    sandbox = Sandbox(os.environ["SDD_SANDBOX_IMAGE_ID"], os.environ["SDD_ARTIFACT_VALIDATION_IMAGE_ID"])

    snapshots = Snapshots()
    class Api(Handler):
        """Разрешён единственный внутренний метод."""

        def dispatch(self):
            self.authorize(token)
            if self.path == "/internal/v1/stage":
                return 200, snapshots.stage(self.read_body())
            if self.path != "/internal/v1/execute":
                raise Rejected(404, "not-found")
            return 200, sandbox.execute(snapshots.resolve(self.read_body()))

    LocalServer(("127.0.0.1", 8093), Api).serve_forever()


if __name__ == "__main__":
    main()
