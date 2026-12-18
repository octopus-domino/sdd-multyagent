"""Private WSL PostgreSQL snapshots. Restore only into a disposable isolated container."""
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys
import time
import uuid


def validate(name):
    if not re.fullmatch(r"[a-f0-9]{32}", name):
        raise ValueError("Invalid snapshot ID")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_archive(folder, name):
    validate(name)
    path = folder / (name + ".dump")
    manifest = folder / (name + ".json")
    for item in (path, manifest):
        if item.is_symlink() or not item.is_file() or item.stat().st_mode & 0o077:
            raise ValueError("Unsafe snapshot permissions")
    meta = json.loads(manifest.read_text())
    if meta["sha256"] != digest(path):
        raise ValueError("Archive checksum mismatch")
    return path, meta


def local(name, create, source, image, database, sql, expected_progress=None, legacy_sql=None):
    validate(name)
    os.umask(0o077)
    folder = Path.home() / ".sdd-bpmn-recovery"
    folder.mkdir(mode=0o700, exist_ok=True)
    if folder.is_symlink() or folder.stat().st_uid != os.getuid() or folder.stat().st_mode & 0o077:
        raise ValueError("Unsafe snapshot directory")

    def pod(*args, data=None, output=subprocess.PIPE, stream=None, timeout=300):
        result = subprocess.run(["/usr/bin/podman", "--remote=false", *args],
                                input=data, stdin=stream, stdout=output, stderr=subprocess.PIPE,
                                check=True, timeout=timeout)
        return result.stdout

    def query(container, statement):
        return pod("exec", "-i", container, "psql", "-XqAt", "-U", "postgres", "-d", database,
                   "-v", "ON_ERROR_STOP=1", data=statement.encode()).decode().strip()

    if create:
        before = query(source, sql)
        if not re.fullmatch(r"(?:[0-9]+[|]){5}[0-9a-f]{64}", before):
            raise ValueError("Unknown progress format")
        if expected_progress is not None and before.split("|")[-1] != expected_progress:
            raise ValueError("Progress changed before snapshot")
        roles = query(source, "SELECT rolname FROM pg_roles WHERE rolname !~ '^pg_' AND rolname <> 'postgres' ORDER BY 1;").splitlines()
        tmp = folder / (name + ".partial")
        with tmp.open("xb") as out:
            pod("exec", source, "pg_dump", "-Fc", "-U", "postgres", "-d", database, output=out)
            out.flush()
            os.fsync(out.fileno())
        if before != query(source, sql):
            raise ValueError("Concurrent activity during snapshot")
        info = dict(progressVersion=2, sha256=digest(tmp), progress=before, roles=roles, image=image, database=database)
        tmp.rename(folder / (name + ".dump"))
        with (folder / (name + ".json")).open("x") as out:
            json.dump(info, out)
            out.flush()
            os.fsync(out.fileno())

    path, meta = read_archive(folder, name)
    version = meta.get("progressVersion", 1)
    if version == 1 and legacy_sql is not None:
        sql = legacy_sql
    elif version != 2:
        raise ValueError("Unsupported snapshot progress version")
    if meta["image"] != image or meta["database"] != database:
        raise ValueError("Snapshot requires its original PostgreSQL image and database")
    if any(not re.fullmatch(r"[a-zA-Z_][a-zA-Z_0-9-]{0,62}", role) for role in meta["roles"]):
        raise ValueError("Unsupported role name")
    # Local-only socket, no host ports, no mounts from the live service, no inherited credentials.
    target = pod("run", "-d", "--pull=never", "--network=none", "--memory=1536m", "--pids-limit=128",
                 "--name", "sdd-restore-" + uuid.uuid4().hex, "-e", "POSTGRES_DB=" + database,
                 "-e", "POSTGRES_PASSWORD=" + uuid.uuid4().hex, image, "postgres", "-c", "listen_addresses=").decode().strip()
    if not re.fullmatch("[0-9a-f]{64}", target):
        raise ValueError("Unexpected restore container identifier")
    try:
        for _ in range(90):
            try:
                # The init process also listens on a socket, wait for the final postgres PID 1.
                if pod("exec", target, "cat", "/proc/1/comm", timeout=10).strip() == b"postgres" and query(target, "SELECT 1;") == "1":
                    break
            except subprocess.CalledProcessError:
                pass
            time.sleep(1)
        else:
            raise RuntimeError("Restore database unavailable")
        if meta["roles"]:
            query(target, "".join('CREATE ROLE "' + r + '" NOLOGIN;' for r in meta["roles"]))
        with path.open("rb") as archive:
            pod("exec", "-i", target, "pg_restore", "--exit-on-error", "--single-transaction",
                "-U", "postgres", "-d", database, stream=archive)
        if query(target, sql) != meta["progress"]:
            raise ValueError("Restored progress mismatch")
        print("PASS: isolated restore " + name + " sha256=" + meta["sha256"])
    finally:
        pod("rm", "-f", "-v", target, output=subprocess.DEVNULL)


def main():
    if os.environ.get("SDD_LOCAL_INFRA") != "podman":
        raise SystemExit("Expected the existing Podman pilot.")
    here = Path(__file__).parent
    pg = runpy.run_path(str(here / "migrate-bpmn.py"))["pg"]
    guard = runpy.run_path(str(here / "check-idle.py"))
    pg.check_podman_target()
    pg.credentials(False)
    create = sys.argv[1:2] == ["--create"] and len(sys.argv) in (2, 3)
    expected_progress = sys.argv[2] if create and len(sys.argv) == 3 else None
    if expected_progress is not None and not re.fullmatch("[a-f0-9]{64}", expected_progress):
        raise SystemExit("Invalid progress digest.")
    if not create and (len(sys.argv) != 3 or sys.argv[1] != "--verify"):
        raise SystemExit("Use --create [progress-sha256] or --verify ID.")
    name = uuid.uuid4().hex if create else sys.argv[2]
    validate(name)
    image = json.loads(subprocess.check_output([*pg.PODMAN, "inspect", pg.PILOT_CONTAINER], timeout=30))[0]["Image"].removeprefix("sha256:")
    expected = json.loads(pg.FRESH.read_text())["images"][pg.PILOT_CONTAINER] if pg.FRESH.exists() else pg.PILOT_IMAGE
    if image != expected or not re.fullmatch("[a-f0-9]{64}", image):
        raise SystemExit("Unexpected PostgreSQL image.")
    args = (name, create, pg.PILOT_CONTAINER, image, pg.DATABASE, guard["PROGRESS"], expected_progress, guard["PROGRESS_V1"])
    script = Path(__file__).read_text(encoding="utf-8").split("\nif __name__ ==")[0] + "\nlocal(*" + repr(args) + ")\n"
    command = [*pg.PODMAN[:pg.PODMAN.index("--exec")], "--exec", "/usr/bin/python3", "-"]
    print("BPMN snapshot ID " + name, flush=True)
    result = subprocess.run(command, input=script.encode(), capture_output=True, timeout=1200)
    if result.returncode or not re.fullmatch(rb"PASS: isolated restore " + name.encode() + rb" sha256=[a-f0-9]{64}", result.stdout.strip()):
        raise SystemExit("Snapshot or isolated restore failed. Refresh blocked. Inspect the private WSL directory.")
    print(result.stdout.decode().strip())


if __name__ == "__main__":
    main()
