"""Paired model trials. Use only a trusted, isolated evaluation runner, never the active pilot."""
import argparse
import json
import os
from pathlib import Path
import statistics
import subprocess
import tempfile
import time

from bridge import COMMIT, HEX, parse, read, require


def measure(case, models, repeats, runner):
    require(COMMIT.fullmatch(case["base"]) and HEX.fullmatch(case["checksSha256"]) and case["case"],
            "unbound benchmark")
    stages=case["stages"]
    require(stages and all(isinstance(s,str) and s for s in stages) and len(set(stages))==len(stages),
            "invalid stage list")
    require(len(set(models))==len(models)>=2 and all(models) and 1<=repeats<=20,"invalid trial count")
    rows=[]
    for trial in range(repeats):
        order=models[trial%len(models):]+models[:trial%len(models)]
        for model in order:
            request=dict(case,model=model,trial=trial)
            start=time.monotonic()
            result=runner(request)
            elapsed=round((time.monotonic()-start)*1000)
            require(all(result[k]==request[k] for k in ("case","base","checksSha256","model","trial")),
                    "foreign evaluation result")
            require(type(result["accepted"]) is bool,"independent verdict required")
            checks=result["checks"]
            require(type(checks) is dict and checks and all(type(v) is bool for v in checks.values())
                    and sorted(checks)==sorted(case["checks"]),"check list mismatch")
            require(not result["accepted"] or all(checks.values()),"failed checks cannot pass")
            cost=result["stages"]
            require(sorted(s["stage"] for s in cost)==sorted(stages),"stage mismatch")
            require(all(type(s[k]) is int and s[k]>=0 for s in cost for k in ("tokens","calls","unknown"))
                    and all(s["calls"]>=s["unknown"] and (s["calls"] or not s["tokens"]) for s in cost),
                    "invalid usage")
            rows.append(dict(model=model,trial=trial,accepted=result["accepted"],checks=checks,
                             stages=cost,elapsedMs=elapsed,tokens=sum(s["tokens"] for s in cost),
                             calls=sum(s["calls"] for s in cost),unknown=sum(s["unknown"] for s in cost)))
    summary={}
    for model in models:
        group=[r for r in rows if r["model"]==model]
        accepted=sum(r["accepted"] for r in group)
        known=all(not r["unknown"] and r["calls"]>0 for r in group)
        total=sum(r["tokens"] for r in group)
        price=case.get("costPerMillionTokens",{}).get(model)
        require(price is None or type(price) in (float,int) and 0<=price<=1e9,"invalid blended rate")
        summary[model]=dict(accepted=accepted,attempts=repeats,successRate=accepted/repeats,
            checksPassed=sum(sum(r["checks"].values()) for r in group),
            checksRun=repeats*len(case["checks"]),usageComplete=known,
            totalTokens=total if known else None,tokensPerAccepted=total/accepted if known and accepted else None,
            estimatedCost=total*price/1e6 if known and price is not None else None,
            medianMs=statistics.median(r["elapsedMs"] for r in group))
    return dict(case=case["case"],base=case["base"],checksSha256=case["checksSha256"],
                currency=case.get("currency"),summary=summary,runs=rows)


def invoke(executable, request):
    env={k:os.environ[k] for k in ("PATH","SystemRoot","LANG") if k in os.environ}
    with tempfile.TemporaryDirectory() as tmp:
        env.update(HOME=tmp, USERPROFILE=tmp, TMPDIR=tmp, TEMP=tmp, TMP=tmp)
        with tempfile.TemporaryFile() as output:
            subprocess.run([executable],input=json.dumps(request).encode(),stdout=output,cwd=tmp,
                           stderr=subprocess.DEVNULL,timeout=600,check=True,env=env)
            require(output.tell()<=4<<20,"evaluation response too large")
            output.seek(0)
            return parse(output.read().decode())


if __name__=="__main__":
    cli=argparse.ArgumentParser()
    cli.add_argument("case")
    cli.add_argument("runner",type=Path)
    cli.add_argument("models",nargs="+")
    cli.add_argument("--repeats",type=int,default=3)
    cli.add_argument("--out",required=True)
    args=cli.parse_args()
    require(args.runner.is_absolute() and args.runner.is_file(),"use an absolute trusted runner path")
    report=measure(read(args.case),args.models,args.repeats,lambda req:invoke(args.runner,req))
    with open(args.out,"x",encoding="utf-8") as file:
        json.dump(report,file,ensure_ascii=False,indent=2,allow_nan=False)
