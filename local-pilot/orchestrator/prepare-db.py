"""Provision only the dedicated local SDD PostgreSQL instance; never reset existing data."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
DB = HERE.parent / "database"
CREDENTIALS = DB / ".env.orchestrator"
FRESH = DB / ".env.fresh"
if FRESH.exists() and os.name == "nt":
    CREDENTIALS = Path(os.environ["LOCALAPPDATA"]) / "SDD-LocalPilot/install/orchestrator.env"
DATABASE = "sdd_orchestrator_test"
KEYS = ("SDD_ORCHESTRATOR_DB_PASSWORD", "SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD")
PODMAN = ["wsl.exe", "-d", "Ubuntu-24.04", "-u", "sddinfra",
          "--cd", "/home/sddinfra", "--exec", "/usr/bin/podman", "--remote=false"]
PILOT_CONTAINER = "sdd-infra-postgres"
PILOT_IMAGE = "51bb91e83b774e6013490fca347232b89fbc0a90034c12be9508d3a8ac275482"
PILOT_VOLUME = "sdd-restored-pilot-pgdata-v2"


def check_podman_target():
    result = subprocess.run(PODMAN + ["inspect", PILOT_CONTAINER],
                            capture_output=True, timeout=30, check=True)
    state = json.loads(result.stdout)[0]
    image, volume = PILOT_IMAGE, PILOT_VOLUME
    if FRESH.exists():
        record = json.loads(FRESH.read_text(encoding="ascii"))
        installation = record["installation"]
        image = record["images"][PILOT_CONTAINER]
        if (not re.fullmatch("[0-9a-f]{32}", installation) or not re.fullmatch("[0-9a-f]{64}", image)
                or state["Id"] != record["containers"][PILOT_CONTAINER]
                or state["Config"]["Labels"].get("sdd.install") != installation):
            raise RuntimeError("Unexpected fresh database target")
        volume = "sdd-platform-" + installation
    mounts = state["Mounts"]
    if (not state["State"]["Running"]
            or state["Image"].removeprefix("sha256:") != image
            or len(mounts) != 1
            or mounts[0]["Type"] != "volume"
            or mounts[0]["Name"] != volume
            or mounts[0]["Destination"] != "/var/lib/postgresql/data"):
        raise RuntimeError("Unexpected restored PostgreSQL target; stop")


def sql(database, statement):
    """Send SQL over stdin to the existing dedicated Compose service. Do not log secrets."""
    backend = os.environ.get("SDD_LOCAL_INFRA", "docker")
    if backend == "podman":
        check_podman_target()
        command = PODMAN + ["exec", "-i", PILOT_CONTAINER, "psql"]
    elif backend == "docker":
        command = ["docker", "compose", "-p", "sdd-pilot-db", "--env-file", str(DB / ".env"),
                   "-f", str(DB / "compose.yaml"), "exec", "-T", "postgres", "psql"]
    else:
        raise RuntimeError("Unknown infrastructure backend")
    command += ["-X", "-q", "-A", "-t", "-U", "postgres", "-d", database,
                "-v", "ON_ERROR_STOP=1"]
    # Compose's .env is authoritative, not unrelated inherited settings.
    env = dict(os.environ)
    env.pop("SDD_PILOT_PG_ADMIN_PASSWORD", None)
    env.pop("SDD_KNOWLEDGE_DB_PASSWORD", None)
    result = subprocess.run(command, input=statement.encode("utf-8"), stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, cwd=DB, env=env, timeout=90)
    if result.returncode:
        # SQL error text can include a statement containing a password.
        raise RuntimeError("Dedicated PostgreSQL command failed; inspect local logs privately. No data removed.")
    return result.stdout.decode("utf-8").strip()


def credentials(create):
    """Persist only local generated credentials; refuse malformed or missing existing credentials."""
    if not CREDENTIALS.exists():
        if not create:
            raise RuntimeError("Existing database without local credential file; stop")
        with CREDENTIALS.open("x", encoding="ascii") as output:
            for name in KEYS:
                output.write(name + "=" + secrets.token_hex(32) + "\n")
    values = {}
    for line in CREDENTIALS.read_text(encoding="ascii").splitlines():
        key, sep, value = line.partition("=")
        if sep != "=" or key not in KEYS or key in values or not re.fullmatch(r"[a-f0-9]{64}", value):
            raise RuntimeError("Invalid local credentials; do not overwrite")
        values[key] = value
    if set(values) != set(KEYS):
        raise RuntimeError("Missing local credentials")
    return values


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--fresh", action="store_true")
    parser.add_argument("--grant-flowable", action="store_true")
    args = parser.parse_args()
    fresh = FRESH.exists() and os.environ.get("SDD_LOCAL_INFRA") == "podman"
    if args.fresh and not fresh:
        raise RuntimeError("New provisioning requires the verified fresh Podman target")
    if not fresh and not (DB / ".env").is_file():
        raise RuntimeError("Start the existing dedicated knowledge database first")
    if sql("sdd_knowledge_test", "SELECT to_regclass('knowledge.document') IS NOT NULL;") != "t":
        raise RuntimeError("Not the expected SDD knowledge container")
    exists = sql("postgres", "SELECT EXISTS(SELECT 1 FROM pg_database WHERE datname='sdd_orchestrator_test');") == "t"
    if os.environ.get("SDD_LOCAL_INFRA") == "podman" and not exists and not args.fresh:
        raise RuntimeError("Restored orchestrator database missing; no automatic initialization")
    values = credentials(not exists and not args.grant_flowable)
    if not exists:
        if args.grant_flowable:
            raise RuntimeError("Orchestrator database not provisioned")
        if sql("postgres", "SELECT count(*) FROM pg_roles WHERE rolname IN ('orchestration_owner','orchestration_app','flowable_owner');") != "0":
            raise RuntimeError("Existing role names; inspect previous initialization; no automatic deletion")
        app, flowable = (values[key] for key in KEYS)
        sql("postgres", f"""
CREATE ROLE orchestration_owner NOLOGIN NOSUPERUSER NOBYPASSRLS;
CREATE ROLE orchestration_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD '{app}';
CREATE ROLE flowable_owner LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD '{flowable}';
CREATE DATABASE sdd_orchestrator_test OWNER orchestration_owner;
REVOKE CONNECT ON DATABASE sdd_orchestrator_test FROM PUBLIC;
GRANT CONNECT ON DATABASE sdd_orchestrator_test TO orchestration_app,flowable_owner;
""")
        migrations = "\n".join((ROOT / "database" / "orchestrator" / name).read_text(encoding="utf-8")
                               for name in ("001-init.sql", "002-workspace.sql", "003-artifact-approval.sql"))
        sql(DATABASE, "REVOKE CREATE ON SCHEMA public FROM PUBLIC;\nCREATE SCHEMA flowable AUTHORIZATION flowable_owner;\n"
            "SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n" + migrations + "\nRESET ROLE;\n")
    protected = sql(DATABASE, """
SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname='orchestration' AND c.relname IN
('run','transition','workspace_note','approval_policy','approval_active','approval_state','approval_event')
AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner=(SELECT oid FROM pg_roles WHERE rolname='orchestration_owner');
""")
    if protected != "7":
        raise RuntimeError("Incomplete domain migration; stop; never reset the database automatically")
    tables = int(sql(DATABASE, "SELECT count(*) FROM pg_tables WHERE schemaname='flowable';"))
    if args.grant_flowable:
        if tables == 0:
            raise RuntimeError("Flowable schema is empty")
        grants = (ROOT / "database" / "orchestrator" / "004-flowable-grants.sql").read_text(encoding="utf-8")
        sql(DATABASE, "\\set app_role orchestration_app\n" + grants)
        print("Flowable runtime grants applied.")
    else:
        print("DOMAIN READY; Flowable tables:", tables)
        print("FLOWABLE_EMPTY" if tables == 0 else "FLOWABLE_PRESENT")


if __name__ == "__main__":
    main()
