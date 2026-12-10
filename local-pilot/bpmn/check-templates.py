"""Offline structural check of committed draft diagrams, not an engine deployment validator."""
from pathlib import Path
import xml.etree.ElementTree as ET
import json

ROOT=Path(__file__).resolve().parents[2]
NS={"b":"http://www.omg.org/spec/BPMN/20100524/MODEL","di":"http://www.omg.org/spec/BPMN/20100524/DI"}
SDD="{urn:sdd:bpmn:authoring:1}"

def check(path):
    raw=path.read_bytes()
    if len(raw)>240000 or b"<!DOCTYPE" in raw.upper() or b"<!ENTITY" in raw.upper():
        raise ValueError(f"{path.name}: unsafe or oversized XML")
    root=ET.fromstring(raw)
    ids=[e.attrib["id"] for e in root.iter() if "id" in e.attrib]
    if len(ids)!=len(set(ids)):
        raise ValueError(f"{path.name}: duplicate IDs")
    known=set(ids)
    for process in root.findall("b:process",NS):
        if process.attrib.get("isExecutable")!="false":
            raise ValueError(f"{path.name}: not a draft")
    for e in root.iter():
        for key in ("sourceRef","targetRef","dataObjectRef","bpmnElement"):
            if key in e.attrib and e.attrib[key] not in known:
                raise ValueError(f"{path.name}: unknown {key}")
        for key in ("inputMappings","settings","condition"):
            if SDD+key in e.attrib:json.loads(e.attrib[SDD+key])
    if not root.findall("di:BPMNDiagram",NS):
        raise ValueError(f"{path.name}: missing visual coordinates")
    print("PASS:",path.name,len(ids),"elements, draft only")

if __name__=="__main__":
    paths=sorted((ROOT/"architecture/bpmn").glob("*.bpmn"))
    if len(paths)!=7:raise RuntimeError("Expected seven draft templates")
    for path in paths:check(path)
    print("PASS: seven draft BPMN templates structurally checked; no Flowable deployment")
