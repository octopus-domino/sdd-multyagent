"""Run an administrator-built compiler image by immutable ID without any bind mounts."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile


def command(image):
    if not re.fullmatch("sha256:[0-9a-f]{64}", image):
        raise ValueError("An approved image ID is required")
    return ["podman", "run", "--rm", "--pull=never", "--network=none", "--read-only",
            "--cap-drop=ALL", "--security-opt=no-new-privileges", "--user=10001:10001",
            "--memory=768m", "--cpus=1", "--pids-limit=128", "--timeout=90",
            "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=128m,mode=1777", "-i", image]


def validate(raw, blob):
    if len(blob)>1500000:
        raise ValueError("Matrix too large")
    model = json.loads(blob)
    if model["schema"]!="SDD-DMN/1" or model["sha256"]!=hashlib.sha256(raw).hexdigest():
        raise ValueError("Compiler input digest mismatch")
    cases=model["cases"]
    if len(cases)!=1008 or len({tuple(row[k] for k in ("stage","phase","change","risk")) for row in cases})!=1008:
        raise ValueError("Incomplete decision matrix")


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image",required=True)
    parser.add_argument("source",type=Path)
    parser.add_argument("output",type=Path)
    args=parser.parse_args()
    with args.source.open("rb") as stream:
        raw=stream.read(1500001)
    if not 0<len(raw)<=1500000:
        raise ValueError("Invalid input size")
    with tempfile.TemporaryFile() as result:
        subprocess.run(command(args.image),input=raw,stdout=result,stderr=subprocess.DEVNULL,
                       check=True,timeout=110)
        result.seek(0)
        blob=result.read(1500001)
    validate(raw,blob)
    with args.output.open("xb") as out:
        out.write(blob)


if __name__=="__main__":
    main()
