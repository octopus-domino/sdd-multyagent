"""Fresh Windows/WSL pilot. Never adopt restored containers or initialize over an existing volume."""
import configparser
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
PILOT = HERE.parent
DB = PILOT / "database"
STATE = DB / ".env.fresh"
ROOT = ["wsl.exe", "-d", "Ubuntu-24.04", "-u", "root", "--cd", "/", "--exec"]
POD = ["wsl.exe", "-d", "Ubuntu-24.04", "-u", "sddinfra", "--cd", "/home/sddinfra", "--exec",
       "/usr/bin/podman", "--remote=false"]
PG = "sdd-infra-postgres"
KDB = "sdd-infra-kaneo-postgres"
APP = "sdd-infra-kaneo"
IMAGES = {PG: "docker.io/pgvector/pgvector:pg16", KDB: "docker.io/library/postgres:16-alpine",
          APP: "ghcr.io/usekaneo/kaneo:2.50.0"}


def wsl_config():
    # Keep unrelated settings. The wizard asks before modifying this dedicated distro.
    result = subprocess.run(ROOT + ["sh", "-c", "if test -f /etc/wsl.conf; then cat /etc/wsl.conf; fi"],
                            capture_output=True, check=True)
    conf = configparser.ConfigParser(interpolation=None)
    conf.optionxform = str
    conf.read_string(result.stdout.decode("utf-8-sig"))
    changed = False
    for section, key, value in (("boot","systemd","true"), ("automount","enabled","false"),
                                ("interop","enabled","false"), ("interop","appendWindowsPath","false")):
        if not conf.has_section(section):
            conf.add_section(section)
        if conf.get(section, key, fallback="").lower() != value:
            conf.set(section, key, value)
            changed = True
    if changed:
        import io
        out = io.StringIO()
        conf.write(out, space_around_delimiters=False)
        subprocess.run(ROOT + ["sh", "-ec", """test ! -L /etc/wsl.conf
if test -f /etc/wsl.conf; then cp -n /etc/wsl.conf /etc/wsl.conf.sdd-original; fi
cat > /etc/wsl.conf.sdd-new
mv /etc/wsl.conf.sdd-new /etc/wsl.conf"""], input=out.getvalue().encode(), check=True)
        print("WSL configuration saved. Terminate Ubuntu-24.04 when idle and repeat installation.")
        return 42
    subprocess.run(ROOT+["bash", "-se"], input=(HERE/"wsl.sh").read_bytes().replace(b"\r\n", b"\n"), check=True)
    return 0


def pod(*args, data=b"", allowed=(0,)):
    result = subprocess.run(POD+list(args), input=data, capture_output=True, timeout=1200)
    if result.returncode not in allowed:
        # Never include environment, credentials, full inspect or container logs.
        raise RuntimeError("Podman failed: " + args[0] + " " + args[1] + " (exit " + str(result.returncode) + ")")
    return result


def exists(kind, name):
    return pod(kind, "exists", name, allowed=(0,1)).returncode == 0


def save(state):
    tmp = STATE.with_suffix(".fresh.tmp")
    tmp.write_text(json.dumps(state), encoding="ascii")
    tmp.replace(STATE)


def ensure(state, name, args, env, volume=None):
    label = state["installation"]
    if not exists("container", name):
        if name in state["containers"]:
            raise RuntimeError("Recorded container missing, inspect before recovery: " + name)
        if volume:
            if not exists("volume",volume):
                pod("volume","create","--label","sdd.install="+label,volume)
            info = json.loads(pod("volume","inspect",volume).stdout)[0]
            if (info.get("Labels") or {}).get("sdd.install") != label:
                raise RuntimeError("Foreign volume")
            args += ["-v", volume+":/var/lib/postgresql/data"]
        if name not in state["images"]:
            print("Pulling", IMAGES[name], flush=True)
            pod("pull", IMAGES[name])
            image = json.loads(pod("image","inspect", IMAGES[name]).stdout)[0]["Id"].removeprefix("sha256:")
            if not re.fullmatch("[0-9a-f]{64}", image):
                raise RuntimeError("Unexpected image ID")
            state["images"][name] = image
            save(state)
        payload = "".join(k+"="+v+"\n" for k,v in env.items()).encode("ascii")
        # Podman CLI may close stdin. Use a private, short-lived Linux env file.
        helper = """import os,subprocess,sys,tempfile
fd,path=tempfile.mkstemp()
try:
    with os.fdopen(fd,"wb") as file:
        file.write(sys.stdin.buffer.read())
    subprocess.run(["/usr/bin/podman","--remote=false","create","--env-file",path,*sys.argv[1:]],
                   check=True,stdout=subprocess.DEVNULL,stdin=subprocess.DEVNULL)
finally:
    os.unlink(path)
"""
        subprocess.run(POD[:-2]+["/usr/bin/python3","-I","-c",helper,"--name",name,"--label",
                                 "sdd.install="+label,"--pull=never",*args,state["images"][name]],
                       input=payload,check=True,timeout=120)
    info = json.loads(pod("inspect", name).stdout)[0]
    if ((info["Config"].get("Labels") or {}).get("sdd.install") != label
            or info["Image"].removeprefix("sha256:") != state["images"].get(name)
            or info["Id"] != state["containers"].get(name,info["Id"])):
        raise RuntimeError("Container identity differs: "+name)
    if volume and not any(m.get("Name")==volume and m["Destination"]=="/var/lib/postgresql/data"
                          for m in info["Mounts"]):
        raise RuntimeError("Unexpected storage")
    state["containers"][name] = info["Id"]
    save(state)
    if not info["State"]["Running"]:
        pod("start",name)
    if volume:
        for _ in range(90):
            if pod("exec",name,"pg_isready","-h","127.0.0.1","-U",env["POSTGRES_USER"],
                   "-d",env["POSTGRES_DB"],allowed=(0,1,2)).returncode==0:
                return
            time.sleep(1)
        raise RuntimeError("PostgreSQL not ready: "+name)


def provision():
    if os.environ.get("SDD_LOCAL_INFRA")!="podman":
        raise RuntimeError("Podman required")
    installation = os.environ["SDD_FRESH_ID"]
    if not re.fullmatch("[0-9a-f]{32}", installation):
        raise RuntimeError("Invalid installation ID")
    values = json.load(sys.stdin)
    if len(values)!=4 or not all(re.fullmatch("[0-9a-f]{64}",v) for v in values.values()):
        raise RuntimeError("Invalid generated credentials")
    if not STATE.exists():
        if any(exists("container", name) for name in IMAGES) or any((DB/f).exists() for f in (".env",".env.orchestrator")):
            raise RuntimeError("Existing installation detected, refusing adoption")
        save(dict(installation=installation,images={},containers={}))
    state = json.loads(STATE.read_text())
    if state["installation"]!=installation:
        raise RuntimeError("Different installation")
    pg = runpy.run_path(str(PILOT/"orchestrator/prepare-db.py"))
    for net in ("sdd-platform-"+installation,"sdd-kaneo-"+installation):
        if not exists("network",net):
            pod("network","create","--label","sdd.install="+installation,net)
        netinfo=json.loads(pod("network","inspect",net).stdout)[0]
        if (netinfo.get("labels") or netinfo.get("Labels") or {}).get("sdd.install")!=installation:
            raise RuntimeError("Foreign network")
    ensure(state,PG,["--network","sdd-platform-"+installation,"-p","127.0.0.1:55432:5432"],
           dict(POSTGRES_DB="sdd_knowledge_test",POSTGRES_USER="postgres",POSTGRES_PASSWORD=values["admin"]),
           "sdd-platform-"+installation)
    sql = pg["sql"]
    if sql("sdd_knowledge_test","SELECT to_regclass('knowledge.document') IS NULL;")=="t":
        init=(DB/"init-knowledge.sql").read_text(encoding="utf-8")
        init=init.replace(r"\getenv app_password SDD_KNOWLEDGE_DB_PASSWORD",r"\set app_password "+values["knowledge"])
        init=init.replace(r"\i /sdd/knowledge-init.sql",(PILOT.parent/"database/knowledge/001-init.sql").read_text(encoding="utf-8"))
        sql("sdd_knowledge_test",init)
    kaneo=dict(POSTGRES_DB="kaneo",POSTGRES_USER="kaneo",POSTGRES_PASSWORD=values["kaneo"])
    net="sdd-kaneo-"+installation
    ensure(state,KDB,["--network",net,"--network-alias","postgres"],kaneo,"sdd-kaneo-"+installation)
    ensure(state,APP,["--network",net,"-p","127.0.0.1:8095:5173"],
           dict(kaneo,AUTH_SECRET=values["auth"],DISABLE_GUEST_ACCESS="true",KANEO_CLIENT_URL="http://127.0.0.1:8095"))
    print("PASS: verified the three fresh Podman containers")


if __name__=="__main__":
    if sys.argv[1:]==["wsl"]:
        sys.exit(wsl_config())
    if sys.argv[1:]!=["provision"]:
        sys.exit("Expected wsl or provision")
    provision()
