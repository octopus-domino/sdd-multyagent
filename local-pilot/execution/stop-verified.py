"""Run as the existing dedicated WSL service account; never kill by a guessed PID.
Only the old admitted pilot processes may be stopped by this cutover utility.
No secrets printed; no volume, image or receipt deletion.
"""
import os
from pathlib import Path
import pwd
import re
import select
import signal
import sqlite3
import subprocess
import sys
import time

OLD_POLICY="ac201b2fc5f75269bebdb6a66ce9d9650a9876fd1f01cea04615c4fbe0197de4"
OLD_IMAGE="sha256:74343c1b44f787de1d8012b04a17e818d9b27f719725a96f1efb0766cafdf025"
ROLES={"gateway":("sddgateway",8089,"tool_gateway.py"),"sandbox":("sddpilot",8093,"sandbox.py")}

def connections(port):
    rows=[]
    for path in ("/proc/net/tcp","/proc/net/tcp6"):
        for line in Path(path).read_text().splitlines()[1:]:
            cols=line.split()
            if int(cols[1].split(":")[1],16)==port:
                rows.append((cols[1],cols[3],cols[9]))
    return rows

def identify(role, gateway_policy=None, postgres=False, java_image=None):
    user,port,filename=ROLES[role]
    identity=pwd.getpwuid(os.geteuid())
    if identity.pw_name!=user or os.geteuid()==0:
        raise RuntimeError("Unexpected Linux identity")
    rows=connections(port)
    listeners=[r for r in rows if r[1]=="0A"]
    if len(listeners)!=1 or listeners[0][0].split(":")[0]!="0100007F":
        raise RuntimeError("Expected one IPv4 loopback listener")
    if any(r[1] not in ("0A","06") for r in rows):
        raise RuntimeError("Active connections; stop other clients and inspect")
    inode="socket:["+listeners[0][2]+"]"
    home=Path(identity.pw_dir)
    matches=[]
    for proc in Path("/proc").iterdir():
        if not proc.name.isdecimal(): continue
        try:
            if proc.stat().st_uid!=os.geteuid(): continue
            args=(proc/"cmdline").read_bytes().split(b"\0")
            if len(args)!=3 or args[0]!=b"/usr/bin/python3" or args[-1]!=b"": continue
            script=Path(os.fsdecode(args[1]))
            relative=script.relative_to(home)
            if len(relative.parts)!=4 or not re.fullmatch(r"sdd-http-[a-f0-9]{12}-[a-f0-9]{8}",relative.parts[0]): continue
            if relative.parts[1:]!=("platform","execution",filename): continue
            if Path(os.readlink(proc/"cwd"))!=home/relative.parts[0]: continue
            if not any(os.readlink(fd)==inode for fd in (proc/"fd").iterdir()): continue
            environ=dict(pair.split(b"=",1) for pair in (proc/"environ").read_bytes().split(b"\0") if b"=" in pair)
            key,expected=(b"SDD_VALIDATION_POLICY_SHA256",OLD_POLICY) if role=="gateway" else (b"SDD_ARTIFACT_VALIDATION_IMAGE_ID",OLD_IMAGE)
            if java_image:
                key,expected=b"SDD_SANDBOX_IMAGE_ID",java_image
            if gateway_policy:
                expected=gateway_policy
                if postgres:
                    if environ.get(b"SDD_RECEIPT_BACKEND")!=b"postgresql":
                        raise RuntimeError("Expected the PostgreSQL gateway")
                elif environ.get(b"SDD_TOOL_RECEIPTS_DB")!=os.fsencode(home/"receipts"/"receipts.db"):
                    raise RuntimeError("Expected the SQLite gateway")
            if environ.get(key)!=expected.encode(): raise RuntimeError("Old runtime fingerprint differs")
            matches.append(int(proc.name))
        except (FileNotFoundError,PermissionError,ProcessLookupError,ValueError):
            continue
    if len(matches)!=1: raise RuntimeError("Cannot identify a unique admitted listener")
    if gateway_policy:
        # There may be abandoned RUNNING rows. Preserve them verbatim. Active clients are rejected above.
        if role!="gateway":raise RuntimeError("Gateway only")
    elif role=="gateway":
        db=home/"receipts"/"receipts.db"
        if db.is_symlink() or not db.is_file(): raise RuntimeError("Receipt DB missing")
        with sqlite3.connect(db.as_uri()+"?mode=ro",uri=True,timeout=3) as con:
            if con.execute("SELECT count(*) FROM receipt WHERE status='RUNNING'").fetchone()[0]:
                raise RuntimeError("Unresolved RUNNING receipts; inspect before cutover")
    else:
        if subprocess.check_output(["/usr/bin/podman","--remote=false","ps","-aq"],timeout=15).strip():
            raise RuntimeError("Existing sandbox containers; inspect before cutover")
    return matches[0],port

def main():
    role,action,*extra=sys.argv[1:]
    policy=None
    java_image=None
    refresh=action=="refresh-stop"
    if refresh:
        if role!="gateway" or len(extra)!=1: raise RuntimeError("Expected admitted gateway")
        action="upgrade-stop"
    upgrade=action in ("upgrade-check","upgrade-stop")
    if upgrade:
        if len(extra)!=1 or role not in ROLES: raise RuntimeError("Bad upgrade parameters")
        if role=="sandbox" and re.fullmatch("sha256:[a-f0-9]{64}",extra[0]):
            java_image=extra[0]
        elif role=="gateway" and re.fullmatch("[a-f0-9]{64}",extra[0]):
            policy=extra[0]
        else:
            raise RuntimeError("Invalid upgrade fingerprint")
        action=action.removeprefix("upgrade-")
    elif extra:
        if role!="gateway" or len(extra)!=1 or not re.fullmatch("[a-f0-9]{64}",extra[0]):
            raise RuntimeError("Invalid gateway policy")
        policy=extra[0]
    if action=="verify-pg" and policy:
        identify(role,policy,postgres=True)
        print("PASS: verified PostgreSQL gateway")
        return
    if role not in ROLES or action not in ("check","stop"): raise RuntimeError("Bad command")
    pid,port=identify(role,policy,postgres=upgrade,java_image=java_image)
    if action=="check":
        print(f"PASS: verified old {role} PID={pid}, idle")
        return
    fd=os.pidfd_open(pid)
    try:
        # Keep a process handle and recheck identity before sending a signal.
        if identify(role,policy,postgres=upgrade,java_image=java_image)!=(pid,port): raise RuntimeError("Listener changed")
        if policy and (not upgrade or refresh):
            os.umask(0o077)
            target=Path.home()/"receipts"/"gateway.policy"
            if refresh and target.exists() and not target.is_symlink() and target.is_file() and target.read_text()!=policy:
                # The verified live PostgreSQL listener, not an earlier SQLite cutover, owns this policy.
                import secrets
                target.rename(target.with_name("gateway.policy."+secrets.token_hex(8)+".bak"))
            if target.is_symlink() or (target.exists() and target.read_text()!=policy):
                raise RuntimeError("Unexpected saved gateway policy")
            if not target.exists():
                with target.open("x") as stream:
                    stream.write(policy)
                    stream.flush()
                    os.fsync(stream.fileno())
        signal.pidfd_send_signal(fd,signal.SIGTERM)
        poll=select.poll();poll.register(fd,select.POLLIN)
        if not poll.poll(30000): raise RuntimeError("Exit unconfirmed")
    finally:
        os.close(fd)
    deadline=time.monotonic()+15
    while time.monotonic()<deadline:
        if not any(r[1]=="0A" for r in connections(port)):
            print(f"PASS: verified old {role} exited, port released")
            return
        time.sleep(.25)
    raise RuntimeError("Listener remains")

if __name__=="__main__":
    main()
