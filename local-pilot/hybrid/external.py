"""Independent approval of the exact reviewed candidate, before the short-lived CI signature."""
import argparse
import base64
import json
from pathlib import Path
import re
import subprocess
import tempfile
import time

from bridge import COMMIT, HEX, digest, read, require

FIELDS=("challenge","base","head","artifactSha256")


def endorse(data, reference, approved_digest, key):
    require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._/-]{0,119}",reference),"bad decision reference")
    require(HEX.fullmatch(data["challenge"]) and COMMIT.fullmatch(data["base"])
            and COMMIT.fullmatch(data["head"]) and data["base"]!=data["head"],"invalid revisions")
    require(digest(data["artifact"])==approved_digest==data["artifactSha256"],"different reviewed document")
    issued=int(time.time())
    binding={k:data[k] for k in FIELDS}
    raw="\n".join(["sdd-external-v1",*binding.values(),reference,str(issued),"APPROVE"]).encode()
    with tempfile.TemporaryDirectory() as tmp:
        path=Path(tmp,"decision")
        path.write_bytes(raw)
        sig=subprocess.check_output(["openssl","pkeyutl","-sign","-rawin","-inkey",str(key),
                                     "-in",str(path)],timeout=15)
    require(len(sig)==64,"Ed25519 required")
    return dict(binding,externalRef=reference,externalIssued=issued,
                externalSignature=base64.b64encode(sig).decode())


def attach(data, receipt):
    require(all(data[k]==receipt[k] for k in FIELDS),"external approval for different commit or artifact")
    return dict(data,**{k:receipt[k] for k in ("externalRef","externalIssued","externalSignature")})


if __name__=="__main__":
    cli=argparse.ArgumentParser()
    for arg in ("candidate","reference","approved_sha256","private_key"):
        cli.add_argument(arg)
    cli.add_argument("--out",required=True)
    args=cli.parse_args()
    approval=endorse(read(args.candidate),args.reference,args.approved_sha256,args.private_key)
    with open(args.out,"x",encoding="utf-8") as file:
        json.dump(approval,file)
