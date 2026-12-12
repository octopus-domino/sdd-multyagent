"""Start one trusted local-pilot HTTP service as its dedicated Linux user.

Credentials arrive via stdin, not command arguments or files. No automatic
restart: an uncertain previous execution requires operator investigation.
"""
import json
import os
from pathlib import Path
import pwd
import re
import socket
import subprocess
import sys
import time
from urllib.request import Request, build_opener, ProxyHandler
from urllib.error import HTTPError, URLError

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "platform" / "execution"))
from sandbox import check_host, environment

JAVA = "sha256:f5ccefb9e1cfdfebd1f0face60c09d68044ecf58404bf3b2a47eaf0316dd579c"
VALIDATION = "sha256:80462859107dbe9ca325ebe94107d37931f8e3201e93e0104a8e986993bdebf5"
POLICY = "650aff32a017da8ef12c38614799bf4e9a97ebe8e2d688c2c9a0bb67966563bd"
TOKENS = ("SDD_SANDBOX_TOKEN", "SDD_TOOL_EXEC_TOKEN",
          "SDD_TOOL_EVIDENCE_TOKEN", "SDD_ARTIFACT_VALIDATE_TOKEN")
SERVICES = {
    "sandbox": ("sddpilot", 8093, "/internal/v1/execute", TOKENS[:1], "sandbox.py"),
    "gateway": ("sddgateway", 8089, "/v1/tools/execute", TOKENS, "tool_gateway.py"),
}


def ready(port, path):
    opener = build_opener(ProxyHandler({}))
    request = Request(f"http://127.0.0.1:{port}{path}", data=b"{}",
                      headers={"Content-Type": "application/json"}, method="POST")
    try:
        with opener.open(request, timeout=1):
            return False
    except HTTPError as exc:
        return exc.code == 401
    except (OSError, URLError):
        return False


def main():
    role = sys.argv[1]
    user, port, path, names, filename = SERVICES[role]
    identity = pwd.getpwuid(os.geteuid())
    if not os.geteuid() or identity.pw_name != user:
        raise RuntimeError("Incorrect Linux service identity")
    payload = json.loads(sys.stdin.buffer.read(16385))
    java, validation, policy = JAVA, VALIDATION, POLICY
    if role == "gateway" and isinstance(payload, dict) and set(payload) == {"credentials", "gatewayPolicy"}:
        # Gateway-only replacement uses the previously verified live policy, never a new sandbox image.
        policy = payload["gatewayPolicy"]
        if not re.fullmatch(r"[a-f0-9]{64}", policy) or (Path(identity.pw_dir) / "receipts" / "gateway.policy").read_text() != policy:
            raise RuntimeError("Expected the previously admitted gateway policy")
        values = payload["credentials"]
    elif isinstance(payload,dict) and set(payload)=={"credentials","admission"}:
        admission=payload["admission"]
        if (not isinstance(admission,dict) or set(admission)!={"sourceCommit","javaImageId","validationImageId","policySha256"}
            or not all(isinstance(v,str) for v in admission.values())
            or not re.fullmatch(r"[a-f0-9]{40}",admission["sourceCommit"])
            or not ROOT.name.startswith("sdd-http-"+admission["sourceCommit"][:12]+"-")
            or not re.fullmatch(r"sha256:[a-f0-9]{64}",admission["javaImageId"])
            or not re.fullmatch(r"sha256:[a-f0-9]{64}",admission["validationImageId"])
            or not re.fullmatch(r"[a-f0-9]{64}",admission["policySha256"])
            or admission["javaImageId"]==admission["validationImageId"]):
            raise RuntimeError("Invalid execution admission manifest")
        java,validation,policy=admission["javaImageId"],admission["validationImageId"],admission["policySha256"]
        values=payload["credentials"]
    else:
        values=payload
    if not isinstance(values,dict) or set(values) != set(names) or any(
        not isinstance(v, str) or not re.fullmatch(r"[!-~]{32,1024}", v)
        for v in values.values()
    ) or len(set(values.values())) != len(values):
        raise RuntimeError("Invalid or non-distinct service credentials")
    # Refuse to replace an existing listener.
    with socket.socket() as sock:
        # Permit a recently closed connection in TIME_WAIT, not a second listener.
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind(("127.0.0.1", port))
    home = Path(identity.pw_dir)
    env = environment()
    env.update(HOME=str(home), USER=user, LOGNAME=user, PYTHONDONTWRITEBYTECODE="1")
    env.update(values)
    if role == "sandbox":
        check_host(java)
        check_host(validation)
        containers = subprocess.check_output(
            ["/usr/bin/podman", "--remote=false", "ps", "-aq"],
            env=environment(), timeout=15).strip()
        if containers:
            raise RuntimeError("Existing Podman containers require investigation")
        env.update(SDD_SANDBOX_IMAGE_ID=java, SDD_ARTIFACT_VALIDATION_IMAGE_ID=validation)
    else:
        if not ready(8093, "/internal/v1/execute"):
            raise RuntimeError("Sandbox HTTP service not ready")
        receipts = home / "receipts"
        if receipts.is_symlink() or not receipts.is_dir() or receipts.stat().st_uid != os.geteuid() or receipts.stat().st_mode & 0o077:
            raise RuntimeError("Private receipt directory required")
        from receipt_store import Receipts
        Receipts()
        env.update(SDD_VALIDATION_POLICY_SHA256=policy, SDD_RECEIPT_BACKEND="postgresql")
    os.umask(0o077)
    # Unique log per launch in the private source directory. No secret file.
    log = ROOT / (role + ".log")
    with log.open("xb") as stream:
        process = subprocess.Popen(
            ["/usr/bin/python3", str(ROOT / "platform" / "execution" / filename)],
            cwd=ROOT, env=env, stdin=subprocess.DEVNULL,
            stdout=stream, stderr=stream, start_new_session=True)
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"{role} exited {process.returncode}; inspect {log}")
        if ready(port, path) and process.poll() is None:
            print(f"PASS: {role} HTTP 401 on unauthenticated request; PID={process.pid}; log={log}")
            return
        time.sleep(0.5)
    raise RuntimeError(f"{role} readiness unconfirmed; inspect PID {process.pid} and {log}; do not restart blindly")


if __name__ == "__main__":
    main()
