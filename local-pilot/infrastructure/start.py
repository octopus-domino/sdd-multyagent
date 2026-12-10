"""Start the migrated local pilot using only restored v2 volumes.

Run from Windows. This is a staged, fail-closed first cutover, not a production
deployment. A failed stage leaves its objects for inspection; no automatic deletion,
initialization of empty PGDATA, password rotation or Docker Desktop calls.
"""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
from urllib.request import build_opener, ProxyHandler

from restore import WSL, PODMAN, PGDATA, RETRY_IMAGES, pod, output, require, sql, verify

ROOT = Path(__file__).resolve().parents[2]
PILOT_VOL = "sdd-restored-pilot-pgdata-v2"
KANEO_VOL = "sdd-restored-kaneo-pgdata-v2"
PILOT_IMAGE = RETRY_IMAGES["sdd-pilot-db_pilot_pgdata"]
KANEO_DB_IMAGE = RETRY_IMAGES["sdd-kaneo_kaneo_data"]
PILOT_DB = "sdd-infra-postgres"
KANEO_DB = "sdd-infra-kaneo-postgres"
KANEO_APP = "sdd-infra-kaneo"
NETWORK = "sdd-infra-kaneo-net"
PILOT_NETWORK = "sdd-infra-pilot-net"
KANEO_TAG = "ghcr.io/usekaneo/kaneo:2.50.0"

def credentials(path, patterns):
    values = {}
    for line in path.read_text(encoding="ascii").splitlines():
        key, sep, value = line.partition("=")
        require(sep == "=" and key in patterns and key not in values
                and re.fullmatch(patterns[key], value) is not None,
                "Invalid local credential file: " + path.name)
        values[key] = value
    require(set(values) == set(patterns), "Missing local credentials: " + path.name)
    return values

def absent(kind, name):
    require(pod(kind, "exists", name, allowed=(0, 1)).returncode == 1,
            f"Existing {kind} {name}; inspect before continuing")

def image_id(reference):
    value = "sha256:" + output("image", "inspect", "--format", "{{.Id}}", reference).removeprefix("sha256:")
    require(re.fullmatch(r"sha256:[a-f0-9]{64}", value) is not None, "Invalid image identifier")
    return value

def assert_volume(volume, uid, gid):
    dest = output("volume", "inspect", "--format", "{{.Mountpoint}}", volume)
    require(dest.startswith("/home/sddinfra/") and dest.endswith("/_data"), "Unexpected volume path")
    require(output("unshare", "/usr/bin/cat", dest + "/PG_VERSION") == "16", "Restored PGDATA required")
    require(output("unshare", "/usr/bin/stat", "-c", "%u:%g", dest) == f"{uid}:{gid}", "PGDATA ownership mismatch")
    require(pod("unshare", "/usr/bin/test", "!", "-e", dest + "/postmaster.pid",
                allowed=(0, 1)).returncode == 0, "Existing postmaster.pid requires review")
    return dest

def wait_db(container, user, database):
    for _ in range(60):
        if output("inspect", "--format", "{{.State.Running}}", container) != "true":
            raise RuntimeError(f"{container} stopped; inspect its logs")
        result = pod("exec", container, "pg_isready", "-U", user, "-d", database,
                     capture=True, allowed=(0, 1, 2, 125, 126, 127, 255), timeout=10)
        if result.returncode == 0:
            return
        time.sleep(2)
    raise RuntimeError(f"{container} readiness not confirmed")

def start_db(name, volume, image, user, database, network_args):
    pod("run", "-d", "--name", name, "--pull=never", *network_args,
        "--volume", f"{volume}:{PGDATA}:nocopy", "--user", "postgres",
        "--entrypoint", "/bin/sh", image, "-ec",
        'test "$(cat "$1/PG_VERSION")" = 16; chmod 700 "$1"; exec postgres -D "$1" -c listen_addresses=*',
        "sdd-postgres", PGDATA)
    wait_db(name, user, database)
    require(sql(name, user, database, "SHOW server_version_num;").startswith("16"), "PostgreSQL 16 required")
    print(f"PASS: {name} database ready", flush=True)

def password_check(image, network, host, user, database, password):
    # Test from a separate network peer, not the database loopback (which may
    # legitimately be trusted by the original image's pg_hba.conf).
    command = WSL + [PODMAN, "--remote=false", "run", "--rm", "-i",
        "--pull=never", "--network", network, "--user", "postgres",
        "--entrypoint", "/bin/sh", image, "-ec",
        'IFS= read -r PGPASSWORD; export PGPASSWORD; exec psql -X -w -h "$1" -U "$2" -d "$3" -At -c "SELECT 1"',
        "sdd-auth-check", host, user, database]
    def attempt(secret):
        return subprocess.run(command, input=(secret + "\n").encode("ascii"),
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)
    good = attempt(password)
    require(good.returncode == 0 and good.stdout.strip() == b"1", f"Existing credential rejected for {user}")
    bad = attempt("intentionally-invalid-local-pilot-password")
    require(bad.returncode != 0, f"Unexpected TCP authentication without valid credential for {user}")
    print(f"PASS: {user} existing credential accepted; invalid credential rejected", flush=True)

def counts(container):
    result = sql(container, "kaneo", "kaneo",
        'SELECT (SELECT count(*) FROM public."user"),'
        '(SELECT count(*) FROM public.workspace),'
        '(SELECT count(*) FROM public.project),'
        '(SELECT count(*) FROM public.task);')
    values = result.split("|")
    require(len(values) == 4 and all(v.isdigit() for v in values), "Kaneo count query failed")
    print("Kaneo: users={}, workspaces={}, projects={}, tasks={}".format(*values), flush=True)
    require(all(int(v) > 0 for v in values), "Expected previously created pilot data missing")
    return values

def create_kaneo(image, values):
    # The temporary file exists only inside the private Linux home and is
    # removed immediately. Secret values never occur in command arguments.
    helper = """
import os, subprocess, sys, tempfile
payload = sys.stdin.buffer.read(8193)
if not payload or len(payload) > 8192:
    raise SystemExit(2)
fd, path = tempfile.mkstemp(prefix=".sdd-kaneo-env-", dir="/home/sddinfra")
try:
    with os.fdopen(fd, "wb") as stream:
        stream.write(payload)
    result = subprocess.run(["/usr/bin/podman", "--remote=false", "run", "-d",
        "--name", "sdd-infra-kaneo", "--pull=never",
        "--network", "sdd-infra-kaneo-net", "-p", "127.0.0.1:8095:5173",
        "--env-file", path, sys.argv[1]], stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)
    if result.returncode:
        raise SystemExit(result.returncode)
    print(result.stdout.decode().strip())
finally:
    os.unlink(path)
"""
    env = {
        "KANEO_CLIENT_URL": "http://127.0.0.1:8095",
        "POSTGRES_DB": "kaneo",
        "POSTGRES_USER": "kaneo",
        "POSTGRES_PASSWORD": values["POSTGRES_PASSWORD"],
        "AUTH_SECRET": values["AUTH_SECRET"],
        "DISABLE_GUEST_ACCESS": "true",
    }
    payload = "".join(f"{key}={value}\n" for key, value in env.items()).encode("ascii")
    result = subprocess.run(WSL + ["/usr/bin/python3", "-c", helper, image],
                            input=payload, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=150)
    require(result.returncode == 0, "Kaneo creation failed; inspect local container state without exposing credentials")
    print("PASS: Kaneo container created", flush=True)

def health():
    opener = build_opener(ProxyHandler({}))
    for _ in range(60):
        try:
            with opener.open("http://127.0.0.1:8095/api/health", timeout=3) as response:
                if response.status == 200:
                    print("PASS: Kaneo Windows HTTP health", flush=True)
                    return
        except OSError:
            pass
        if output("inspect", "--format", "{{.State.Running}}", KANEO_APP) != "true":
            raise RuntimeError("Kaneo exited; inspect local logs privately")
        time.sleep(2)
    raise RuntimeError("Kaneo Windows HTTP health not confirmed")

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--finalize-kaneo", action="store_true",
                        help="Verify and cleanly stop the already running isolated Kaneo recovery container")
    args = parser.parse_args()
    require(shutil.disk_usage(ROOT).free >= 8 * 1024**3, "Less than 8 GiB free before cutover")
    db = credentials(ROOT / "local-pilot/database/.env",
                     {"SDD_PILOT_PG_ADMIN_PASSWORD": "[a-f0-9]{64}", "SDD_KNOWLEDGE_DB_PASSWORD": "[a-f0-9]{64}"})
    kaneo = credentials(ROOT / "local-pilot/kaneo/.env",
                        {"KANEO_IMAGE_TAG": "2[.]50[.]0", "POSTGRES_PASSWORD": "[a-f0-9]{64}", "AUTH_SECRET": "[a-f0-9]{64}"})
    require(output("info", "--format", "{{.Host.Security.Rootless}}") == "true", "Rootless Podman required")
    expected = [KANEO_VOL + "-check"] if args.finalize_kaneo else []
    require(output("ps", "-a", "--format", "{{.Names}}").splitlines() == expected,
            "Unexpected infrastructure containers; inspect before starting")
    absent("network", NETWORK)
    absent("network", PILOT_NETWORK)
    require(image_id(PILOT_IMAGE) == PILOT_IMAGE and image_id(KANEO_DB_IMAGE) == KANEO_DB_IMAGE,
            "Previously verified PostgreSQL image ID mismatch")
    assert_volume(PILOT_VOL, 999, 999)
    if args.finalize_kaneo:
        before = counts(KANEO_VOL + "-check")
        verify(KANEO_VOL, KANEO_DB_IMAGE, "kaneo", "kaneo", reuse_running=True)
    else:
        before = None
    assert_volume(KANEO_VOL, 70, 70)
    if pod("image", "exists", KANEO_TAG, allowed=(0, 1)).returncode == 1:
        pod("pull", KANEO_TAG, timeout=1200)
    app_image = image_id(KANEO_TAG)
    print("Kaneo application image:", app_image, flush=True)
    require(shutil.disk_usage(ROOT).free >= 6 * 1024**3, "Less than 6 GiB free after image pull")
    pod("network", "create", NETWORK)
    pod("network", "create", PILOT_NETWORK)
    start_db(PILOT_DB, PILOT_VOL, PILOT_IMAGE, "postgres", "sdd_knowledge_test",
             ["--network", PILOT_NETWORK, "--network-alias", "pilot-postgres",
              "-p", "127.0.0.1:55432:5432"])
    require(sql(PILOT_DB, "postgres", "sdd_knowledge_test", "SELECT count(*) FROM knowledge.document;") == "3",
            "Previously verified knowledge count differs")
    password_check(PILOT_IMAGE, PILOT_NETWORK, "pilot-postgres", "knowledge_app", "sdd_knowledge_test", db["SDD_KNOWLEDGE_DB_PASSWORD"])
    start_db(KANEO_DB, KANEO_VOL, KANEO_DB_IMAGE, "kaneo", "kaneo",
             ["--network", NETWORK, "--network-alias", "postgres"])
    password_check(KANEO_DB_IMAGE, NETWORK, "postgres", "kaneo", "kaneo", kaneo["POSTGRES_PASSWORD"])
    after = counts(KANEO_DB)
    require(before is None or before == after, "Kaneo record counts changed during cutover")
    create_kaneo(app_image, kaneo)
    health()
    print("PASS: migrated infrastructure; original Docker data and backups retained", flush=True)


if __name__ == "__main__":
    main()
