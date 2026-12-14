"""Direct synthetic acceptance of the exact Sandbox command, without HTTP."""
from pathlib import Path
import subprocess
import sys
import time
import threading
import json
import os
from contextlib import contextmanager
import uuid

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "platform" / "execution"))
from protocol import canonical
from sandbox import HOST_SECONDS, check_host, command, bounded_process, environment

JAVA_PROBE = r"""
import java.nio.file.*;
import java.net.*;
import java.util.*;
public class PilotTest {
    public static void main(String[] args) throws Exception {
        String status = Files.readString(Path.of("/proc/self/status"));
        if (!status.matches("(?s).*\\nSeccomp:\\s+2\\s.*")) throw new AssertionError("seccomp");
        if (!status.matches("(?s).*\\nNoNewPrivs:\\s+1\\s.*")) throw new AssertionError("no-new-privileges");
        if (!status.matches("(?s).*\\nCapEff:\\s+0+\\s.*")) throw new AssertionError("capabilities");
        if (!status.matches("(?s).*\\nUid:\\s+10001\\s+10001\\s+10001\\s+10001\\s.*")) throw new AssertionError("uid");
        if (!Files.getFileStore(Path.of("/")).isReadOnly()) throw new AssertionError("root filesystem");
        if (Collections.list(NetworkInterface.getNetworkInterfaces()).stream().anyMatch(i -> !i.getName().equals("lo")))
            throw new AssertionError("network interface");
        if (!Files.readString(Path.of("/sys/fs/cgroup/memory.max")).strip().equals("805306368")) throw new AssertionError("memory");
        if (!Files.readString(Path.of("/sys/fs/cgroup/pids.max")).strip().equals("128")) throw new AssertionError("pids");
        if (!Files.readString(Path.of("/sys/fs/cgroup/cpu.max")).strip().equals("100000 100000")) throw new AssertionError("cpu");
        Files.writeString(Path.of("/work/probe.txt"), "synthetic");
        System.out.println("JAVA_ISOLATION_PROBE_OK");
    }
}
"""


class ProbeTimeout(RuntimeError):
    """Only the fixed first probe can be repeated after confirmed cleanup."""


def report_timeout(name):
    """Best-effort state only. The container may already have been auto-removed."""
    try:
        result = subprocess.run(
            ["/usr/bin/podman", "--remote=false", "container", "inspect",
             "--format", "status={{.State.Status}} oom={{.State.OOMKilled}} started={{.State.StartedAt}}", name],
            env=environment(), capture_output=True, timeout=5)
        state = result.stdout.decode("utf-8", errors="replace").strip() if not result.returncode else ""
    except (OSError, subprocess.TimeoutExpired):
        state = ""
    print("Sandbox timeout:", name, state or "state unavailable (possibly auto-removed)", flush=True)


def snapshot(name, elapsed):
    """Observe only this synthetic container. Never print command lines or environment."""
    for args in (["container", "inspect", "--format", "{{.State.Status}}", name],
                 ["top", name, "pid", "etime", "comm"]):
        try:
            result = subprocess.run(["/usr/bin/podman", "--remote=false", *args],
                                    env=environment(), stdin=subprocess.DEVNULL,
                                    capture_output=True, timeout=3)
        except (OSError, subprocess.TimeoutExpired) as exc:
            print(f"LIVE +{elapsed}s {args[0]}: {type(exc).__name__}", flush=True)
            return
        data = result.stderr if result.returncode else result.stdout
        print(f"LIVE +{elapsed}s {args[0]} rc={result.returncode}:",
              data[:1000].decode("utf-8", errors="replace").strip(), flush=True)
        if result.returncode or (args[0] == "container" and data.strip() != b"running"):
            return


@contextmanager
def observe(name):
    """Collect live status before Podman's 60s timeout without extending the job deadline."""
    stop = threading.Event()
    start = time.monotonic()

    def watch():
        for elapsed in (5, 20, 45, 65):
            if stop.wait(max(0, start + elapsed - time.monotonic())):
                return
            snapshot(name, elapsed)

    thread = threading.Thread(target=watch, daemon=True)
    thread.start()
    try:
        yield
    finally:
        stop.set()
        thread.join()


def run(image, profile, files, expected, label, markers=()):
    """Run one unique synthetic job and verify that cleanup has completed."""
    job = dict(requestId=str(uuid.uuid4()), runId=str(uuid.uuid4()),
               snapshotSha256="a" * 64, profile=profile, files=files)
    name = "sdd-" + job["requestId"].replace("-", "")
    started = time.monotonic()
    print(f"START: {label} {name} host limit={HOST_SECONDS}s", flush=True)
    try:
        with observe(name):
            code, reason, output = bounded_process(command(image, name), canonical(job))
        elapsed = time.monotonic() - started
        log = output.decode('utf-8', errors='replace')
        if code != expected or reason is not None or any(marker not in log for marker in markers):
            # Only fixed synthetic inputs: no credentials or user-generated source are sent.
            print(log[-6000:], flush=True)
            if reason == "timeout":
                report_timeout(name)
                raise ProbeTimeout(f"{label}: host timeout after {elapsed:.1f}s, output={len(output)} bytes")
            raise RuntimeError(f"{label}: expected exit {expected}, got {code}, reason={reason}")
    finally:
        cleanup = subprocess.run(["/usr/bin/podman", "--remote=false", "rm", "-f", "--ignore", name],
                                 env=environment(), capture_output=True, timeout=15)
        if cleanup.returncode:
            raise RuntimeError("Cleanup not confirmed; stop and inspect")
    print("PASS:", label, f"({elapsed:.1f}s)", flush=True)


def java_probe(image):
    run(image, "java-verify", {"PilotTest.java": JAVA_PROBE}, 0,
        "Java execution and isolation probe", ("JAVA_ISOLATION_PROBE_OK",))


def verify_java(image):
    """Retry a cold start once, always with a fresh job and the same limits."""
    for attempt in range(2):
        try:
            java_probe(image)
            return
        except ProbeTimeout:
            if attempt:
                raise
            print("First probe timed out. Cleanup confirmed. Retrying once in 5s.", flush=True)
            time.sleep(5)


def storage_report():
    """Report the actual rootless graph filesystem, without enumerating other containers."""
    try:
        info = subprocess.run(["/usr/bin/podman", "--remote=false", "info", "--format=json"],
                              env=environment(), stdin=subprocess.DEVNULL, capture_output=True,
                              timeout=15, check=True)
        store = json.loads(info.stdout)["store"]
        fs = os.statvfs(store["graphRoot"])
        free = fs.f_bavail * fs.f_frsize / (1024 ** 3)
        print(f"STORAGE driver={store['graphDriverName']} free={free:.2f} GiB "
              f"free_inodes={fs.f_favail}", flush=True)
    except (OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError) as exc:
        print("STORAGE unavailable:", type(exc).__name__, flush=True)


def main():
    image = sys.argv[1]
    check_host(image)
    print("PASS: rootless + seccomp + delegated cgroups + immutable image")
    if sys.argv[2:] == ["--probe-only"]:
        storage_report()
        java_probe(image)
        return
    if sys.argv[2:]:
        raise SystemExit("Unexpected smoke arguments")
    verify_java(image)
    run(image, "java-verify", {"PilotTest.java": "public class PilotTest { public static void main(String[] a) { throw new AssertionError(); } }"}, 1, "negative Java execution", ("java.lang.AssertionError",))
    seed = HERE / "maven-seed"
    files = {path.relative_to(seed).as_posix(): path.read_text(encoding="utf-8")
             for path in seed.rglob("*") if path.is_file() and (path.name == "pom.xml" or path.suffix == ".java")}
    run(image, "maven-verify", files, 0, "offline Maven + JUnit", ("BUILD SUCCESS", "Tests run: 1, Failures: 0, Errors: 0"))
    path = "src/test/java/org/sdd/pilot/ProbeTest.java"
    files[path] = files[path].replace("assertEquals(7,", "assertEquals(8,")
    run(image, "maven-verify", files, 1, "negative JUnit", ("BUILD FAILURE", "Tests run: 1, Failures: 1, Errors: 0", "expected: <8> but was: <7>"))
    files[path] = (seed / path).read_text(encoding="utf-8")
    ui = HERE / "browser-seed"
    files.update({p.relative_to(ui).as_posix(): p.read_text(encoding="utf-8") for p in ui.rglob("*") if p.is_file()})
    run(image, "maven-verify", files, 0, "Chromium + Spring + API", ("UI_PASS AC_UI 360", "UI_PASS AC_UI 1280"))
    suite = "src/test/browser/ui.json"
    files[suite] = files[suite].replace('"7"', '"8"')
    run(image, "maven-verify", files, 1, "negative Chromium", ("UI_FAILED",))
    print("PASS: exact Sandbox Java/Maven container command; not a full security audit")


if __name__ == "__main__":
    main()
