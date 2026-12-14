"""Focused new-policy HTTP acceptance, using only committed synthetic fixtures."""
import copy
import importlib.util
import json
from pathlib import Path

spec = importlib.util.spec_from_file_location("smoke_http", Path(__file__).with_name("smoke-http.py"))
http = importlib.util.module_from_spec(spec)
spec.loader.exec_module(http)

def main():
    http.require(http.os.environ.get("SDD_ORCHESTRATOR_WORKER_ENABLED") == "false", "Disable worker")
    http.require(http.os.environ.get("SDD_VALIDATION_POLICY_SHA256") == http.POLICY, "Unexpected policy")
    source = json.loads(http.source("examples/US-DEMO-001/typed/new-api.json"))
    old = source["artifacts"][1]
    def part(step, kinds, files, change="NONE"):
        return dict(schemaVersion="1.0", stepId=step, title=step, summary="Synthetic HTTP admission",
                    nodes=[n for n in old["nodes"] if n["kind"] in kinds],
                    files={k:v for k,v in old["files"].items() if k in files}, apiChange=change)
    source["schemaVersion"] = "2.0"
    source["service"] = "calculator"
    source["expectedStep"] = "api"
    source["artifacts"][1:2] = [
        part("architecture", {"ADR"}, set()),
        part("architecture-model", {"ARCH_MODEL"}, {"architecture-model.json"}),
        part("api", {"INTERFACE"}, {"openapi.json"}, "NEW")]
    def verify(bundle, status, rules, forbidden=()):
        payload = http.job("artifact-verify", {"bundle.json": json.dumps(bundle, ensure_ascii=False)})
        return http.verify("/v1/tools/validate", http.VALIDATION, payload, status, http.IMAGE, rules, forbidden)
    req = copy.deepcopy(source)
    req["expectedStep"] = "requirements"
    req["artifacts"] = req["artifacts"][:1]
    unrelated = ("spectral","checkstyle","pmd","shellcheck","oasdiff")
    verify(req,"PASS",("TRC-GRAPH","TRC-SPHINX"),unrelated)
    verify(source,"PASS",("TRC-GRAPH","TRC-SPHINX","API-SPECTRAL","API-MODEL-LINK"),("checkstyle","pmd","shellcheck","oasdiff"))
    broken=copy.deepcopy(source)
    api=broken["artifacts"][-1]
    doc=json.loads(api["files"]["openapi.json"])
    del doc["paths"]["/status"]["get"]["responses"]["default"]
    api["files"]["openapi.json"]=json.dumps(doc)
    result=verify(broken,"FAIL",())
    http.require(any(c["validator"]=="spectral" and c["status"]=="FAIL" for c in result["result"]["validationReport"]["checks"]), "Expected Spectral failure")
    seed = "local-pilot/sandbox/maven-seed/"
    names = ("pom.xml", "src/main/java/org/sdd/pilot/BrowserApp.java", "src/main/java/org/sdd/pilot/Probe.java", "src/test/java/org/sdd/pilot/ProbeTest.java")
    http.verify("/v1/tools/execute", http.EXEC, http.job("maven-verify", {name:http.source(seed+name) for name in names}),"PASS",http.JAVA)
    print("PASS: v2 HTTP policy, immutable receipts, scoped validators and existing Java execution; no model.")

if __name__=="__main__":
    main()
