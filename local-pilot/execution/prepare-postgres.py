"""Provision a separate DB on the verified pilot cluster. Never rotate existing credentials."""
import base64
import hashlib
import hmac
import os
from pathlib import Path
import runpy
import secrets
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
DB = "sdd_tool_gateway"
ROLE = "sdd_tool_app"


def verifier(password):
    """Send only a SCRAM verifier to the local cluster's psql stdin."""
    salt = secrets.token_bytes(16)
    salted = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 4096)
    stored = hashlib.sha256(hmac.digest(salted, b"Client Key", "sha256")).digest()
    server = hmac.digest(salted, b"Server Key", "sha256")
    a, b, c = [base64.b64encode(x).decode("ascii") for x in (salt, stored, server)]
    return f"SCRAM-SHA-256$4096:{a}${b}:{c}"


def provision(sql, install):
    roles = sql("postgres", f"SELECT count(*) FROM pg_roles WHERE rolname='{ROLE}';")
    databases = sql("postgres", f"SELECT count(*) FROM pg_database WHERE datname='{DB}';")
    if roles == "0" and databases == "0":
        password = secrets.token_hex(32)
        install(password)
        sql("postgres", f"CREATE ROLE {ROLE} LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS PASSWORD '{verifier(password)}';")
    elif roles != "1":
        raise RuntimeError("Unexpected partial PostgreSQL setup")
    if sql("postgres", f"""SELECT rolcanlogin AND NOT (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication)
        AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member=pg_roles.oid)
        FROM pg_roles WHERE rolname='{ROLE}';""") != "t":
        raise RuntimeError("Unexpected gateway role")
    if databases == "0":
        sql("postgres", f"CREATE DATABASE {DB} TEMPLATE template0 ENCODING 'UTF8';")
    if sql(DB, "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database();") != "postgres":
        raise RuntimeError("Unexpected database owner")
    if sql(DB, "SELECT count(*) FROM pg_namespace WHERE nspname='tool_gateway';") == "0":
        if sql(DB, "SELECT count(*) FROM pg_tables WHERE schemaname NOT IN ('pg_catalog','information_schema');") != "0":
            raise RuntimeError("Unexpected existing database contents")
        sql(DB, f"REVOKE ALL ON DATABASE {DB} FROM PUBLIC; GRANT CONNECT ON DATABASE {DB} TO {ROLE};"
                "REVOKE ALL ON SCHEMA public FROM PUBLIC;\n" +
                (ROOT / "database/tool-gateway/001-receipts.sql").read_text(encoding="utf-8"))
    if sql(DB, """SELECT count(*) FROM pg_tables WHERE schemaname='tool_gateway'
            AND tablename IN ('receipt','cutover') AND tableowner='postgres';""") != "2":
        raise RuntimeError("Unexpected gateway schema")


def install(password):
    code = """import os, pathlib, sys
p=pathlib.Path.home()/'receipts'
if p.is_symlink() or not p.is_dir() or p.stat().st_uid!=os.geteuid() or p.stat().st_mode & 0o077:
    raise SystemExit('Expected private receipt directory')
os.umask(0o077)
with (p/'postgres.key').open('xb') as f:
    f.write(sys.stdin.buffer.read())
    f.flush()
    os.fsync(f.fileno())
"""
    subprocess.run(["wsl.exe", "-d", "Ubuntu-24.04", "-u", "sddgateway", "--cd", "/", "--exec",
                    "/usr/bin/python3", "-I", "-c", code], input=password.encode(), check=True, timeout=30)


def seal(sql):
    if sql(DB, "SELECT count(*) FROM tool_gateway.cutover;") != "1":
        raise RuntimeError("Missing import record")
    sql(DB, """BEGIN;
        REVOKE INSERT ON tool_gateway.cutover, tool_gateway.receipt FROM sdd_tool_app;
        GRANT INSERT(id,run_id,snapshot,profile,input_sha,bundle_sha,status)
            ON tool_gateway.receipt TO sdd_tool_app;
        COMMIT;""")


if __name__ == "__main__":
    if os.environ.get("SDD_LOCAL_INFRA") != "podman":
        sys.exit("Expected the existing Podman pilot")
    pg = runpy.run_path(str(ROOT / "local-pilot/orchestrator/prepare-db.py"))
    pg["check_podman_target"]()
    if sys.argv[1:] == ["--seal"]:
        seal(pg["sql"])
    else:
        provision(pg["sql"], install)
    print("PASS: verified PostgreSQL target and gateway schema")
