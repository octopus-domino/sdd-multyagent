"""Restore only the two verified local-pilot PostgreSQL backups into fresh rootless volumes.

Run on Windows. The source archives are read-only; binary tar streams are sent
directly to WSL, not through PowerShell text pipelines. No secrets are read.
"""
import argparse
import hashlib
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tarfile
import tempfile
import time

WSL = ["wsl.exe", "-d", "Ubuntu-24.04", "-u", "sddinfra",
       "--cd", "/home/sddinfra", "--exec"]
PODMAN = "/usr/bin/podman"
PREFIX = "version-pack-data/community/docker/volumes"
CASES = (
    ("sdd-pilot-db_pilot_pgdata", "sdd-restored-pilot-pgdata",
     "docker.io/pgvector/pgvector:1.0.0-pg16-bookworm", "postgres", "sdd_knowledge_test"),
    ("sdd-kaneo_kaneo_data", "sdd-restored-kaneo-pgdata",
     "docker.io/library/postgres:16-alpine", "kaneo", "kaneo"),
)
PGDATA = "/var/lib/postgresql/data"
RETRY_IMAGES = {
    "sdd-pilot-db_pilot_pgdata": "sha256:51bb91e83b774e6013490fca347232b89fbc0a90034c12be9508d3a8ac275482",
    "sdd-kaneo_kaneo_data": "sha256:1041b4d17c2e92c48f1a882907c9a8adc558a9662addf35f351b22e4f629d3ab",
}


def run(*args, capture=False, stdin=None, timeout=180, allowed=(0,)):
    result = subprocess.run(WSL + list(args), stdin=stdin if stdin is not None else subprocess.DEVNULL,
                            stdout=subprocess.PIPE if capture else None,
                            check=False, timeout=timeout)
    if result.returncode not in allowed:
        raise RuntimeError(f"Command failed ({result.returncode}): {args[0]} {args[1]}")
    return result


def pod(*args, **kwargs):
    return run(PODMAN, "--remote=false", *args, **kwargs)


def output(*args):
    return pod(*args, capture=True).stdout.decode("utf-8").strip()


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def checksum(path):
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def inspect_archive(path, volume, expected):
    require(checksum(path) == expected, f"Checksum mismatch: {path.name}")
    prefix = f"{PREFIX}/{volume}/_data"
    with tarfile.open(path, "r:gz") as archive:
        members = {}
        total = 0
        for item in archive:
            name = item.name.removeprefix("./")
            parts = PurePosixPath(name).parts
            require(PurePosixPath(name).as_posix() == name, "Noncanonical archive path")
            require(name == prefix or name.startswith(prefix + "/"), "Unexpected archive member")
            require(".." not in parts and name not in members and "\\" not in name, "Unsafe or duplicate archive member")
            require(item.isfile() or item.isdir(), "Special file requires review")
            members[name] = item
            total += item.size
            require(total <= 2 * 1024**3, "Archive data limit exceeded")
        root = members.get(prefix)
        require(root is not None and root.isdir(), "PGDATA directory metadata missing")
        version = archive.extractfile(members[prefix + "/PG_VERSION"]).read().strip()
        require(version == b"16", "Unsupported PostgreSQL major version")
        require(members[prefix + "/global/pg_control"].isfile(), "Missing pg_control")
        require(any(n.startswith(prefix + "/pg_wal/") and m.isfile() for n, m in members.items()), "Missing WAL")
        require(prefix + "/postmaster.pid" not in members, "Stale postmaster.pid requires review; do not remove automatically")
    print(f"PASS: {volume} checksum and archive structure; {total / 1024**2:.1f} MiB; owner {root.uid}:{root.gid}", flush=True)
    return root.uid, root.gid, root.mode & 0o777


def normalize_archive(path, volume, destination):
    """Emit relative PGDATA member names; do not rely on tar strip semantics."""
    prefix = f"{PREFIX}/{volume}/_data"
    seen = set()
    with tarfile.open(path, "r:gz") as source, tarfile.open(
            fileobj=destination, mode="w:gz", format=tarfile.PAX_FORMAT) as target:
        for item in source:
            name = item.name.removeprefix("./")
            require(name == prefix or name.startswith(prefix + "/"), "Unexpected archive member")
            relative = "." if name == prefix else name[len(prefix) + 1:]
            require(PurePosixPath(relative).as_posix() == relative
                    and not relative.startswith("/") and ".." not in PurePosixPath(relative).parts
                    and "\\" not in relative and relative not in seen, "Unsafe relative member")
            require(item.isfile() or item.isdir(), "Special file requires review")
            seen.add(relative)
            item.name = relative
            # A PAX path override would undo the new member name.
            item.pax_headers = {k: v for k, v in item.pax_headers.items() if k != "path"}
            target.addfile(item, source.extractfile(item) if item.isfile() else None)
    destination.seek(0)


def sql(container, user, database, statement):
    return output("exec", container, "psql", "-X", "-w", "-v", "ON_ERROR_STOP=1",
                  "-U", user, "-d", database, "-At", "-c", statement)


def verify(volume, image, user, database):
    name = volume + "-check"
    # No published ports or external network during recovery/acceptance.
    pod("run", "-d", "--name", name, "--network=none", "--pull=never",
        "--volume", f"{volume}:{PGDATA}:nocopy",
        "--user", "postgres", "--entrypoint", "postgres", image,
        "-D", PGDATA, "-c", "listen_addresses=")
    accepted = False
    try:
        for _ in range(60):
            result = pod("exec", name, "pg_isready", "-U", user, "-d", database,
                         capture=True, allowed=(0, 1, 2, 125, 126, 127), timeout=10)
            if result.returncode == 0:
                break
            if output("inspect", "--format", "{{.State.Running}}", name) != "true":
                raise RuntimeError(f"{name} exited; inspect its local logs")
            time.sleep(2)
        else:
            raise RuntimeError(f"{name} readiness not confirmed")
        version = sql(name, user, database, "SHOW server_version_num;")
        require(version.isdigit() and 160000 <= int(version) < 170000, "Unexpected running PostgreSQL version")
        if database == "sdd_knowledge_test":
            docs = sql(name, user, database, "SELECT count(*) FROM knowledge.document;")
            ext = sql(name, user, database, "SELECT extversion FROM pg_extension WHERE extname='vector';")
            require(bool(ext), "pgvector extension missing")
            require(sql(name, user, database, "SELECT '[1,2]'::vector <-> '[1,2]'::vector;") == "0",
                    "pgvector execution failed")
            exists = sql(name, user, database, "SELECT count(*) FROM pg_database WHERE datname='sdd_orchestrator_test';")
            require(exists == "1", "Orchestrator database missing")
            domain = sql(name, user, "sdd_orchestrator_test",
                         "SELECT count(*) FROM pg_tables WHERE schemaname='orchestration';")
            flowable = sql(name, user, "sdd_orchestrator_test",
                           "SELECT count(*) FROM pg_tables WHERE schemaname='flowable';")
            require(int(domain) > 0, "Orchestrator domain schema missing")
            print(f"SDD: knowledge documents={docs}; pgvector={ext}; domain tables={domain}; Flowable tables={flowable}")
        else:
            tables = sql(name, user, database, "SELECT count(*) FROM pg_tables WHERE schemaname='public';")
            require(int(tables) > 0, "Kaneo schema missing")
            print(f"Kaneo: public tables={tables}")
            print(sql(name, user, database,
                      "SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename;"))
        accepted = True
    finally:
        # Keep a failed candidate for diagnosis; never touch source archives or volumes.
        pod("stop", "--time", "30", name, timeout=50)
        if accepted:
            pod("rm", name)
    print(f"PASS: {volume} PostgreSQL opened, queried and stopped", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--backup", required=True, type=Path)
    retry = parser.add_mutually_exclusive_group()
    retry.add_argument("--retry-v2", action="store_true",
                       help="Use fresh -v2 volumes and previously downloaded exact images")
    retry.add_argument("--resume-v2", action="store_true",
                       help="Verify and reuse only the first restored v2 volume; require the second to be absent")
    args = parser.parse_args()
    pinned = args.retry_v2 or args.resume_v2
    cases = tuple((source, volume + ("-v2" if pinned else ""), tag, user, database)
                  for source, volume, tag, user, database in CASES)
    base = args.backup.resolve()
    require(shutil.disk_usage(base).free >= 10 * 1024**3, "Less than 10 GiB free before restore")
    manifest = {}
    for line in (base / "SHA256SUMS").read_text(encoding="ascii").splitlines():
        match = re.fullmatch(r"([a-f0-9]{64})  ([A-Za-z0-9_.-]+\.tar\.gz)", line)
        require(match is not None and match[2] not in manifest, "Invalid manifest")
        manifest[match[2]] = match[1]
    require(set(manifest) == {case[0] + ".tar.gz" for case in CASES}, "Unexpected manifest contents")
    require(output("info", "--format", "{{.Host.Security.Rootless}}") == "true", "Rootless Podman required")
    metadata = {}
    resume_volume = cases[0][1] if args.resume_v2 else None
    if args.resume_v2:
        require(not output("ps", "-aq"), "Existing infrastructure containers require investigation before resuming")
    for source, volume, tag, user, database in cases:
        path = base / (source + ".tar.gz")
        metadata[volume] = inspect_archive(path, source, manifest[path.name])
        for kind, name in (("volume", volume), ("container", volume + "-check")):
            expected = 0 if kind == "volume" and name == resume_volume else 1
            require(pod(kind, "exists", name, allowed=(0, 1)).returncode == expected,
                    f"Unexpected {kind} state for {name}; do not overwrite or retry blindly")
    images = {}
    for source, volume, tag, user, database in cases:
        if pinned:
            reference = RETRY_IMAGES[source]
        else:
            pod("pull", tag, timeout=1200)
            reference = tag
        image = output("image", "inspect", "--format", "{{.Id}}", reference)
        image = "sha256:" + image.removeprefix("sha256:")
        require(re.fullmatch(r"sha256:[a-f0-9]{64}", image) is not None, "Invalid image ID")
        if pinned:
            require(image == RETRY_IMAGES[source], "Previously downloaded image identity mismatch")
        uid, gid, mode = metadata[volume]
        for flag, expected in (("-u", uid), ("-g", gid)):
            actual = output("run", "--rm", "--network=none", "--pull=never", "--entrypoint", "/usr/bin/id",
                            image, flag, "postgres")
            require(actual == str(expected), f"Image postgres {flag} differs from source; review ownership")
        images[volume] = image
        print(f"IMAGE: {volume} {image}", flush=True)
    require(shutil.disk_usage(base).free >= 8 * 1024**3, "Less than 8 GiB free after image pulls")
    for source, volume, tag, user, database in cases:
        uid, gid, mode = metadata[volume]
        if volume != resume_volume:
            pod("volume", "create", volume)
        dest = output("volume", "inspect", "--format", "{{.Mountpoint}}", volume)
        require(dest.startswith("/home/sddinfra/") and dest.endswith("/_data"), "Unexpected volume location")
        with tempfile.TemporaryFile(mode="w+b", dir=base) as archive:
            normalize_archive(base / (source + ".tar.gz"), source, archive)
            if volume == resume_volume:
                # Read-only comparison before reusing data from the failed mount attempt.
                pod("unshare", "/usr/bin/tar", "-dz", "--numeric-owner",
                    "-C", dest, "-f", "-", stdin=archive, timeout=300)
                require(pod("unshare", "/usr/bin/test", "!", "-e", dest + "/postmaster.pid",
                            allowed=(0, 1)).returncode == 0, "Existing postmaster.pid requires review")
                print(f"PASS: {volume} restored files match backup; reusing without extraction", flush=True)
            else:
                pod("unshare", "/usr/bin/tar", "-xz", "--numeric-owner", "--same-owner",
                    "--same-permissions", "-C", dest, "-f", "-",
                    stdin=archive, timeout=300)
        if volume != resume_volume:
            pod("unshare", "/usr/bin/chown", f"{uid}:{gid}", dest)
            pod("unshare", "/usr/bin/chmod", format(mode, "o"), dest)
        require(pod("unshare", "/usr/bin/test", "-f", dest + "/PG_VERSION", allowed=(0, 1)).returncode == 0,
                "Restored PG_VERSION missing")
        verify(volume, images[volume], user, database)
    print("PASS: both restored PostgreSQL clusters; isolated checks complete; no application cutover")


if __name__ == "__main__":
    main()
