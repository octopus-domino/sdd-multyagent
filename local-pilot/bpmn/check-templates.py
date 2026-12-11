"""Offline structural check of committed draft diagrams, not an engine deployment validator."""
from pathlib import Path
import xml.etree.ElementTree as ET
import json
import math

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
    # DI geometry is independent of task/routing semantics. Verify actual authored waypoints.
    b="{"+NS["b"]+"}"
    di="{"+NS["di"]+"}"
    dc="{http://www.omg.org/spec/DD/20100524/DC}"
    waypoint="{http://www.omg.org/spec/DD/20100524/DI}waypoint"
    by_id={e.get("id"):e for e in root.iter() if e.get("id")}
    count=0
    for plane in root.iter(di+"BPMNPlane"):
        rects={}
        for shape in plane.findall(di+"BPMNShape"):
            key=shape.get("bpmnElement")
            item=by_id.get(key)
            if item is None:raise ValueError(f"{path.name}: unknown shape")
            kind=item.tag.removeprefix(b)
            if kind in {"lane","participant","group","process","collaboration"} or (kind=="subProcess" and shape.get("isExpanded")=="true"):continue
            bounds=shape.find(dc+"Bounds")
            if bounds is None:raise ValueError(f"{path.name}: missing bounds {key}")
            x,y,w,h=(float(bounds.get(k)) for k in ("x","y","width","height"))
            if not all(map(math.isfinite,(x,y,w,h))) or w<=0 or h<=0:raise ValueError(f"{path.name}: invalid bounds {key}")
            rects[key]=(x,y,w,h)
        for edge in plane.findall(di+"BPMNEdge"):
            key=edge.get("bpmnElement")
            item=by_id.get(key)
            if item is None:raise ValueError(f"{path.name}: unknown edge")
            source,target=item.get("sourceRef"),item.get("targetRef")
            if source not in rects or target not in rects:continue
            pts=[(float(p.get("x")),float(p.get("y"))) for p in edge.findall(waypoint)]
            if len(pts)<2 or not all(math.isfinite(v) for p in pts for v in p):raise ValueError(f"{path.name}: invalid waypoints {key}")
            for (ax,ay),(bx,by) in zip(pts,pts[1:]):
                if ax!=bx and ay!=by:raise ValueError(f"{path.name}: diagonal edge {key}")
                for rid,(x,y,w,h) in rects.items():
                    if rid in (source,target):continue
                    hit=(ax==bx and x<ax<x+w and max(ay,by)>y and min(ay,by)<y+h) or (ay==by and y<ay<y+h and max(ax,bx)>x and min(ax,bx)<x+w)
                    if hit:raise ValueError(f"{path.name}: {key} intersects {rid}")
            count+=1
    print("PASS:",path.name,len(ids),"elements,",count,"orthogonal edges without block intersections; draft only")

if __name__=="__main__":
    paths=sorted((ROOT/"architecture/bpmn").glob("*.bpmn"))
    manifest=json.loads((ROOT/"architecture/bpmn/catalog.json").read_text(encoding="utf-8"))
    by_id={row["id"]:row for row in manifest}
    if len(by_id)!=len(manifest) or set(by_id)!={p.stem for p in paths}:raise RuntimeError("Template manifest mismatch")
    for row in manifest:
        if not set(row["children"]).issubset(by_id):raise RuntimeError("Unknown template child")
    for path in paths:
        check(path)
        root=ET.parse(path).getroot()
        if path.stem!="SDD_Support":
            for task in list(root.iter("{"+NS["b"]+"}userTask"))+list(root.iter("{"+NS["b"]+"}serviceTask")):
                for key in ("executorKind","operationKey","operationRevision","inputMappings","outputMappings","outputName"):
                    if not task.get(SDD+key):raise RuntimeError(f"{path.name}: incomplete task metadata {task.get('id')} {key}")
            for gateway in root.iter("{"+NS["b"]+"}exclusiveGateway"):
                flows=[e for e in root.iter("{"+NS["b"]+"}sequenceFlow") if e.get("sourceRef")==gateway.get("id")]
                if len(flows)>1 and any(not e.get(SDD+"condition") and e.get("id")!=gateway.get("default") for e in flows):
                    raise RuntimeError(f"{path.name}: unconfigured branch {gateway.get('id')}")
    print(f"PASS: {len(paths)} draft BPMN templates structurally checked; no Flowable deployment")
