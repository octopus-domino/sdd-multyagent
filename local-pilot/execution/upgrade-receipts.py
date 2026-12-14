"""Windows coordinator. Secret values only enter WSL on stdin."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WSL = ["wsl.exe", "-d", "Ubuntu-24.04", "-u", "sddgateway", "--cd"]
TOKENS = ("SDD_SANDBOX_TOKEN", "SDD_TOOL_EXEC_TOKEN", "SDD_TOOL_EVIDENCE_TOKEN", "SDD_ARTIFACT_VALIDATE_TOKEN")


def run(*cmd, data=b"", capture=False):
    return subprocess.run(cmd, input=data, check=True, cwd=ROOT, stdout=subprocess.PIPE if capture else None).stdout


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--initialize-empty", action="store_true")
    parser.add_argument("--refresh", action="store_true")
    args = parser.parse_args()
    if args.refresh and args.offline:
        parser.error("Refresh requires the active PostgreSQL gateway")
    if args.initialize_empty and not args.offline:
        sys.exit("Empty initialization requires offline mode")
    if run("git", "status", "--porcelain", "--untracked-files=no", "--", "platform/execution", "local-pilot/execution",
           "database/tool-gateway", "local-pilot/orchestrator", "local-pilot/bpmn", capture=True):
        sys.exit("Expected clean committed gateway sources")
    head = run("git", "rev-parse", "HEAD", capture=True).decode().strip()
    policy = run(sys.executable, "-B", HERE.parent/"orchestrator/policy-hash.py", capture=True).decode().strip()
    if not re.fullmatch("[0-9a-f]{40}", head) or not re.fullmatch("[0-9a-f]{64}", policy):
        sys.exit("Unexpected source or policy")
    dest = f"/home/sddgateway/sdd-http-{head[:12]}-{secrets.token_hex(4)}"
    run(*WSL, "/", "--exec", "/usr/bin/python3", "-I", "-c",
        "import psycopg; print('WSL psycopg',psycopg.__version__)")
    archive = run("git", "archive", head, "platform/execution", "local-pilot/execution", capture=True)
    run(*WSL, "/", "--exec", "/usr/bin/mkdir", "-m", "700", dest)
    run(*WSL, dest, "--exec", "/usr/bin/tar", "-xf", "-", data=archive)
    py = [*WSL, dest, "--exec", "/usr/bin/python3", "-B"]
    probe = """import runpy
module=runpy.run_path('local-pilot/execution/stop-verified.py')
print(int(any(row[1]=='0A' for row in module['connections'](8089))))
"""
    state = run(*py, "-c", probe, capture=True).strip()
    if state not in (b"0", b"1"):
        sys.exit("Cannot identify Tool Gateway state")
    active = state == b"1"
    if args.offline and active:
        sys.exit("Offline migration requires a stopped Tool Gateway")
    stop = [*py, "local-pilot/execution/stop-verified.py", "gateway"]
    if not args.offline:
        credentials = {k: os.environ[k] for k in TOKENS}
        if len(set(credentials.values())) != 4 or any(not re.fullmatch("[!-~]{32,1024}", v) for v in credentials.values()):
            sys.exit("Invalid or duplicate service credentials")
        if args.refresh:
            # Refresh an admitted PostgreSQL installation even after a crash between stop and launch.
            # Do not open the retired SQLite store or initialize an empty database.
            run(*py, "-c", "import sys; sys.path.insert(0,'platform/execution'); "
                "from receipt_store import Receipts; Receipts()")
            if active:
                run(*stop, "verify-pg", policy)
                run(sys.executable, "-B", HERE.parent/"bpmn/check-idle.py")
                run(*stop, "refresh-stop", policy)
            # launch independently verifies the exact saved policy and listener ownership.
            payload = json.dumps(dict(credentials=credentials, gatewayPolicy=policy)).encode()
            run(*py, "local-pilot/execution/launch.py", "gateway", data=payload)
            print("PASS: PostgreSQL gateway refreshed", head)
            return
        if active:
            probe = """from pathlib import Path
from receipt_store import connect
if not (Path.home()/'receipts/postgres.key').exists():
    print(0)
else:
    with connect() as db:
        print(db.execute('SELECT count(*) FROM tool_gateway.cutover').fetchone()[0])
"""
            sealed = run(*py, "-c", "import sys; sys.path.insert(0,'platform/execution')\n" + probe,
                         capture=True).strip()
            if sealed == b"1":
                run(*stop, "verify-pg", policy)
                run(*py, "platform/execution/migrate_receipts.py", "--check")
                print("PASS: PostgreSQL already active, history verified")
                return
            run(*stop, "check", policy)
        else:
            run(*py, "-c", "from pathlib import Path; import sys; "
                "sys.exit(int((Path.home()/'receipts/gateway.policy').read_text()!=sys.argv[1]))", policy)
    run(sys.executable, "-B", HERE/"prepare-postgres.py")
    migration = [*py, "platform/execution/migrate_receipts.py"]
    if args.initialize_empty:
        migration.append("--initialize-empty")
    run(*migration, "--check")
    if active:
        run(sys.executable, "-B", HERE.parent/"bpmn/check-idle.py")
        run(*stop, "stop", policy)
    run(*migration)
    run(sys.executable, "-B", HERE/"prepare-postgres.py", "--seal")
    if not args.offline:
        payload = json.dumps(dict(credentials=credentials, gatewayPolicy=policy)).encode()
        run(*py, "local-pilot/execution/launch.py", "gateway", data=payload)
    print("PASS: PostgreSQL receipts verified. Source commit", head)


if __name__ == "__main__":
    main()
