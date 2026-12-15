"""Prepare new SDLC revisions from Git. No updates of the running BPMN history."""
import argparse
import base64
import copy
import json
from pathlib import Path
import subprocess
import tempfile

from bridge import digest, read, require
from sync import collect


def canonical(obj):
    return json.dumps(obj,sort_keys=True,ensure_ascii=False,separators=(",",":"),allow_nan=False)


def fingerprint(obj):
    return digest(canonical(obj))


def propose(config):
    docs, graph = config["documents"], config["graph"]
    require(docs.keys() == graph["depends"].keys() and docs, "document graph incomplete")
    linked = {}
    for key, spec in docs.items():
        require(spec["owner"] in config["publicKeys"] and spec["artifact"]["stepId"] == key, "owner or stage")
        for path, source in spec.get("sources",{}).items():
            require(path in spec["artifact"]["files"] and source.split("/")[0] in config["repositories"]
                    and key in graph["owners"].get(source,[]), "invalid source binding")
            linked[source] = None
    scan = collect(config,linked)
    require(not scan["fullReview"], "unknown paths require mapping and full review")
    require(scan["changed"], "no changes")
    proposals = {}
    for key in scan["affected"]:
        spec = docs[key]
        artifact = copy.deepcopy(spec["artifact"])
        for path, source in spec.get("sources",{}).items():
            if source in scan["changed"]:
                artifact["files"][path] = linked[source]
        proposals[key] = dict(owner=spec["owner"], previous=fingerprint(spec["artifact"]),
                              artifact=artifact, changedFiles=sorted(p for p in scan["changed"]
                                  if key in graph["owners"].get(p,[])),
                              reviewDependencies=sorted(set(graph["depends"][key]) & set(scan["affected"])))
    return dict(schema="sdd-revision-1", baseline=fingerprint(config), scan=scan, documents=proposals)


def message(batch, owner):
    require(any(doc["owner"] == owner for doc in batch["documents"].values()), "unassigned owner")
    return ("sdd-owner-v1\n"+owner+"\n"+fingerprint(batch)+"\nAPPROVE").encode()


def approve(batch, owner, key):
    with tempfile.TemporaryDirectory() as tmp:
        path=Path(tmp,"request")
        path.write_bytes(message(batch,owner))
        sig=subprocess.check_output(["openssl","pkeyutl","-sign","-rawin","-inkey",str(key),
                                     "-in",str(path)],timeout=15)
        require(len(sig)==64,"expected Ed25519")
        return dict(owner=owner,batch=fingerprint(batch),signature=base64.b64encode(sig).decode())


def release(config, batch, approvals):
    # Rebuild the proposal from current heads. Signatures cover the complete dependency closure.
    require(fingerprint(propose(config)) == fingerprint(batch), "stale or modified proposal")
    owners={doc["owner"] for doc in batch["documents"].values()}
    require(len(approvals)==len(owners) and {a["owner"] for a in approvals}==owners,"missing or duplicate owner")
    keys=set()
    with tempfile.TemporaryDirectory() as tmp:
        data, signature, pub = (Path(tmp,n) for n in ("request","signature","public.der"))
        for receipt in approvals:
            owner=receipt["owner"]
            require(receipt["batch"]==fingerprint(batch),"wrong batch")
            key=base64.b64decode(config["publicKeys"][owner],validate=True)
            require(len(key)==44 and key.startswith(bytes.fromhex("302a300506032b6570032100"))
                    and key not in keys,"expected distinct Ed25519 owner keys")
            keys.add(key)
            pub.write_bytes(key)
            data.write_bytes(message(batch,owner))
            signature.write_bytes(base64.b64decode(receipt["signature"],validate=True))
            subprocess.run(["openssl","pkeyutl","-verify","-rawin","-pubin","-keyform","DER",
                            "-inkey",str(pub),"-in",str(data),"-sigfile",str(signature)],
                           stdout=subprocess.DEVNULL,check=True,timeout=15)
    require(collect(config)["heads"]==batch["scan"]["heads"],"head moved during review")
    out=copy.deepcopy(config)
    for alias,sha in batch["scan"]["heads"].items():
        out["repositories"][alias]["base"]=sha
    for name,row in batch["documents"].items():
        out["documents"][name]["artifact"]=row["artifact"]
    out["review"]=dict(parent=batch["baseline"],batch=fingerprint(batch),approvals=approvals)
    return out


if __name__=="__main__":
    cli=argparse.ArgumentParser()
    commands=cli.add_subparsers(dest="action",required=True)
    for name,fields in (("prepare","config"),("approve","batch owner key"),("release","config batch")):
        parser=commands.add_parser(name)
        for field in fields.split():
            parser.add_argument(field)
        if name=="release":
            parser.add_argument("approvals",nargs="+")
        parser.add_argument("--out",required=True)
    args=cli.parse_args()
    if args.action=="prepare":
        result=propose(read(args.config))
    elif args.action=="approve":
        result=approve(read(args.batch),args.owner,args.key)
    else:
        result=release(read(args.config),read(args.batch),[read(p) for p in args.approvals])
    with open(args.out,"x",encoding="utf-8") as file:
        json.dump(result,file,ensure_ascii=False,indent=2)
