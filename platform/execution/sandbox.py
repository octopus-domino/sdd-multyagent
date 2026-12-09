"""Sandbox: выделенный rootless Podman-исполнитель. Только локальные вызовы от Tool Gateway."""
import hashlib
import json
import os
import re
import selectors
import subprocess
import sys
import time
from protocol import Handler, LocalServer, Rejected, canonical, digest, execution, secret

PODMAN = "/usr/bin/podman"
OUTPUT_LIMIT = 65536
CONTAINER_SECONDS = 60
HOST_SECONDS = 75


def environment():
    """Передаёт Podman только необходимые системные переменные, не токены приложения."""
    allowed = ("HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS", "USER", "LOGNAME")
    return {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8",
            **{name: os.environ[name] for name in allowed if name in os.environ}}


def command(image, name):
    """Фиксированная команда. Нет bind mounts, устройств, сокетов и сети."""
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", image) or not re.fullmatch(r"sdd-[0-9a-f]{32}", name):
        raise ValueError("Invalid trusted configuration")
    return [PODMAN, "--remote=false", "run", "--rm", "--name", name, "--pull=never", "--network=none",
            "--pid=private", "--ipc=private", "--uts=private", "--userns=keep-id:uid=10001,gid=10001",
            "--user=10001:10001", "--cap-drop=ALL", "--security-opt=no-new-privileges",
            "--read-only", "--read-only-tmpfs=false", "--image-volume=ignore", "--unsetenv-all", "--tmpfs=/work:rw,nosuid,nodev,size=256m,mode=1777",
            "--tmpfs=/tmp:rw,nosuid,nodev,noexec,size=64m,mode=1777", "--workdir=/work",
            "--env=HOME=/work", "--http-proxy=false", "--memory=768m", "--memory-swap=768m",
            "--cpus=1", "--pids-limit=128", "--ulimit=nofile=256:256", "--timeout=60",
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


def bounded_process(args, payload):
    """Читает и пишет неблокирующие каналы; ограничивает память, вывод и время.
    При неопределённом исходе результат не считается успешным.
    """
    deadline = time.monotonic() + HOST_SECONDS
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
                        elif len(output) + len(part) > OUTPUT_LIMIT:
                            output.extend(part[:OUTPUT_LIMIT - len(output)])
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
        return code, reason, hashlib.sha256(output).hexdigest(), len(output)
    finally:
        if process.poll() is None:
            process.kill()
            process.wait(timeout=5)
        for stream in (process.stdin, process.stdout):
            if not stream.closed:
                stream.close()


class Sandbox:
    """Изолированный исполнитель с отказом при неизвестном состоянии очистки."""

    def __init__(self, image):
        check_host(image)
        self.image = image
        self.healthy = True

    def execute(self, payload):
        """Выполняет только фиксированный профиль; вход передаётся по stdin."""
        if not self.healthy:
            raise Rejected(503, "sandbox-quarantined")
        execution(payload)
        name = "sdd-" + payload["requestId"].replace("-", "")
        # Уникальное имя и отсутствие повторов предотвращают параллельное исполнение той же попытки.
        self.healthy = False
        started = time.monotonic()
        result = None
        try:
            code, reason, output_hash, output_bytes = bounded_process(command(self.image, name), canonical(payload))
            if reason:
                status = "ERROR"
            elif code == 0:
                status = "PASS"
            elif code in (125, 126, 127) or code is None or code < 0:
                status, reason = "ERROR", "runtime-failed"
            else:
                status, reason = "FAIL", "command-failed"
            result = dict(status=status, exitCode=code, reason=reason, outputSha256=output_hash,
                          outputBytes=output_bytes, imageId=self.image, inputSha256=digest(payload),
                          durationMs=int((time.monotonic() - started) * 1000))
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
    sandbox = Sandbox(os.environ["SDD_SANDBOX_IMAGE_ID"])

    class Api(Handler):
        """Разрешён единственный внутренний метод."""

        def dispatch(self):
            self.authorize(token)
            if self.path != "/internal/v1/execute":
                raise Rejected(404, "not-found")
            return 200, sandbox.execute(self.read_body())

    LocalServer(("127.0.0.1", 8093), Api).serve_forever()


if __name__ == "__main__":
    main()
