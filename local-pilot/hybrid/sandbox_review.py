"""Run a preloaded offline ACP reviewer in a disposable rootless Podman container."""
import argparse
import json
import re
import shutil
import subprocess
import uuid

from acp_review import review
from bridge import require, ticket


def command(podman, image, name, timeout):
    require(re.fullmatch(r"sha256:[0-9a-f]{64}", image), "pin an immutable local image")
    require(type(timeout) is int and 1 <= timeout <= 600, "invalid deadline")
    return [podman,"--remote=false","run","--rm","--pull=never","--name",name,
            "--network=none","--read-only","--read-only-tmpfs=false","--user=65534:65534",
            "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=64m,mode=1777","--workdir=/tmp",
            "--env=HOME=/tmp","--http-proxy=false","--cap-drop=ALL","--security-opt=no-new-privileges",
            "--pids-limit=64","--memory=2g","--memory-swap=2g","--cpus=2",
            "--timeout="+str(timeout),"-i",image.removeprefix("sha256:")]


def isolated(task, image, timeout=120):
    podman=shutil.which("podman")
    require(podman, "run in Linux or WSL with Podman")
    name="sdd-review-"+uuid.uuid4().hex
    cmd=command(podman,image,name,timeout)
    local=subprocess.check_output([podman,"--remote=false","image","inspect",cmd[-1]],timeout=20)
    images=json.loads(local)
    require(len(images)==1 and images[0]["Id"].removeprefix("sha256:")==cmd[-1],"image identity changed")
    info=subprocess.check_output([podman,"--remote=false","info","--format","json"],timeout=20)
    host=json.loads(info)["host"]
    require(host["security"]["rootless"] is True and host["security"]["seccompEnabled"] is True
            and host["cgroupVersion"]=="v2","rootless Podman with seccomp and cgroup v2 required")
    try:
        answer=review(cmd,task,timeout,session_dir="/tmp",container_client=True)
        return dict(answer,image=image,advisory=True)
    finally:
        subprocess.run([podman,"--remote=false","rm","--force","--ignore",name],
                       stdout=subprocess.DEVNULL,timeout=20,check=True)


if __name__=="__main__":
    cli=argparse.ArgumentParser()
    cli.add_argument("ticket")
    cli.add_argument("image")
    cli.add_argument("--timeout",type=int,default=120)
    args=cli.parse_args()
    print(json.dumps(isolated(ticket(args.ticket),args.image,args.timeout)))
