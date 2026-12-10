"""Read-only comparison of old calculator history and receipts before/after v3 cutover."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path

HERE=Path(__file__).resolve().parent
def load(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
    return module

calc=load("calc",HERE/"calculator-run.py")
# smoke-http imports its sibling smoke.py.
import sys
sys.path.insert(0,str(HERE.parent/"execution"))
http=load("smoke_http",HERE.parent/"execution"/"smoke-http.py")
RUN="a35a57f4-838f-4e94-af07-71795199dc51"
WORKFLOW="aa2db01108dc35cbf5a0045ce6ea8d309dcd43525986d6e403e6dc561c5b3c11"
POLICY_ID="986227fe-dd3d-4bd3-a582-24993e98b270"
POLICY_SHA="2cf7180251126c887f6c3782c71d27e4594f7d2b7f8810b9e575a21bc107d6da"
DOCS={"CALC-SCOPE":"3d3bf3cc107c9dbae3d4520d2568035cc99ec8f1dc3ed14c8cd28fa1002e4bd9",
      "CALC-ENGINEERING":"a3b2e04a779e64534bd13b99ec8894feb2d3713d87ca1f43d2299d63d51b9055",
      "CALC-QUALITY":"540d5b409a63ac4a3873d57670973622c20ad7e6b8dcb2d9f16970fdb5a4f3b4"}

def require(ok,msg):
    if not ok: raise RuntimeError(msg)

def digest(value):
    return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode()).hexdigest()

def capture(after):
    me=calc.call("/v1/workspace/me")
    require(me["id"]=="operator" and me["scope"]=="demo","Unexpected operator")
    page=calc.page()
    require(len(page)==1 and page[0]["id"]==RUN,"Unexpected workspace contents")
    details=calc.call("/v1/workspace/runs/"+RUN)
    s=details["summary"]
    require(s["status"]=="BLOCKED" and s["stage"]=="DESIGN" and s["workflowSha256"]==WORKFLOW,"Original blocked run required")
    require(s["contextPackageId"] is not None,"Original package absent")
    active=calc.call("/v1/approvals/config")["active"]
    require(active["id"]==POLICY_ID and active["sha256"]==POLICY_SHA,"Matrix mismatch")
    docs={}
    for id,expected in DOCS.items():
        doc=calc.call("/v1/workspace/knowledge/documents/"+id)
        require(doc["sha256"]==expected and hashlib.sha256(doc["content"].encode()).hexdigest()==expected,"Active document mismatch: "+id)
        docs[id]=doc["sha256"]
    receipts={}
    for draft in details["history"]:
        v=draft.get("validation")
        if not v or not v.get("receiptId"): continue
        receipt=http.call("/v1/tools/evidence",http.EVIDENCE,
            {"receiptId":v["receiptId"],"runId":RUN,"snapshotSha256":v["snapshotSha256"]})
        require(receipt["status"]==v["status"] and receipt["receiptId"]==v["receiptId"],"Historical receipt mismatch")
        receipts[v["receiptId"]]=digest(receipt)
    require(bool(receipts),"No historical validation receipts")
    if after:
        require(me["workerEnabled"] is False and len(me["steps"])==16 and [x["id"] for x in me["steps"][1:4]]==["architecture","architecture-model","api"],"New graph or worker mismatch")
        require(details.get("workflowCurrent") is False and s.get("graphVersion")==1,"Historical run not isolated")
        require("knowledge:write" in me["permissions"],"Editor permission absent")
    # Normalize only stable historical fields; v3 adds optional provenance metadata.
    draft_keys=("stepId","role","stage","attempt","content","sha256","modelRevision","modelSha256","contractSha256","validation")
    old={"summary":{k:s[k] for k in ("id","storyId","version","status","step","stage","attempts","failure","snapshotSha256","workflowSha256","contextPackageId")},
         "history":[{k:d.get(k) for k in draft_keys} for d in details["history"]],
         "current":[{k:d.get(k) for k in draft_keys} for d in details["drafts"]],
         "notes":details["notes"],"decisions":details["decisions"],"sources":details["sources"],
         "story":details["story"],"matrix":active["sha256"],"docs":docs,"receipts":receipts}
    return {"fingerprint":digest(old),"run":RUN,"version":s["version"],"attempts":s["attempts"],"receiptCount":len(receipts)}

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=("before","after"))
    parser.add_argument("checkpoint",type=Path)
    args=parser.parse_args()
    state=capture(args.action=="after")
    if args.action=="before":
        with args.checkpoint.open("x",encoding="utf-8") as file:json.dump(state,file)
        print("PASS: original blocked run, knowledge, matrix and historical receipts checkpoint")
    else:
        require(json.loads(args.checkpoint.read_text(encoding="utf-8"))==state,"Original historical state changed")
        print("PASS: historical run, source content, notes, decisions, matrix and receipts unchanged; worker disabled")
    print("Historical validation receipts:",state["receiptCount"])

if __name__=="__main__":main()
