import {test} from "node:test";
import assert from "node:assert/strict";
import {projectDiagram} from "../src/bpmn/lane-layout.ts";
import {roleVisual,visualKind} from "../src/bpmn/role-visuals.ts";
import {segmentHits} from "../src/bpmn/edge-router.mjs";
const node=(id:string,type:string,kind:string,role:string)=>({id,type,kind,role,name:id,operation:"",output:""});
const nodes=[node("start","bpmn:StartEvent","",""),node("draft","bpmn:ServiceTask","AGENT","analyst"),
 node("review","bpmn:UserTask","HUMAN","analyst"),node("arch","bpmn:UserTask","HUMAN","architect"),
 node("gate","bpmn:ExclusiveGateway","",""),node("end","bpmn:EndEvent","","")];
const edges=[["start","draft"],["draft","review"],["review","arch"],["arch","gate"],["gate","end"],["gate","draft"]].map(([from,to],i)=>({id:"e"+i,from,to,name:""}));
test("role colors distinguish agent and human while preserving shared role icon",()=>{
 assert.equal(visualKind("bpmn:ServiceTask","AGENT"),"AGENT");assert.equal(visualKind("bpmn:UserTask",""),"HUMAN");
 assert.equal(roleVisual("AGENT","analyst","").path,roleVisual("HUMAN","analyst","").path);
 assert.notEqual(roleVisual("HUMAN","architect","").path,roleVisual("HUMAN","analyst","").path);
});
test("both visual layouts preserve graph and avoid node intersections",()=>{
 const original=JSON.stringify({nodes,edges});
 for(const withLanes of [false,true]){
  const layout=projectDiagram(nodes,edges,withLanes);
  assert.equal(layout.nodes.length,nodes.length);assert.equal(layout.edges.length,edges.length);assert.deepEqual(layout.failed,[]);
  assert.equal(layout.lanes.length>0,withLanes);
  if(withLanes){assert.notEqual(layout.nodes.find(n=>n.id==="draft")?.lane,layout.nodes.find(n=>n.id==="review")?.lane);}
  for(const e of layout.edges)for(let i=1;i<e.points.length;i++)
   assert.ok(!layout.nodes.some(n=>n.id!==e.from&&n.id!==e.to&&segmentHits(e.points[i-1],e.points[i],n)));
  assert.deepEqual(projectDiagram(nodes,edges,withLanes),layout);
 }
 assert.equal(JSON.stringify({nodes,edges}),original);
});
import {simpleFlow} from "../src/bpmn/business-route.ts";
test("simplified view keeps control flow, separates returns and never connects disconnected steps",()=>{
 const input=[...nodes,node("obj","bpmn:DataObjectReference","",""),node("extra","bpmn:Task","SERVICE","")];
 const rows=simpleFlow(input,[...edges,{id:"data",from:"draft",to:"obj",name:""}]);
 assert.equal(rows.length,nodes.length+1);
 assert.equal(rows.find(r=>r.node.id==="end")?.next,undefined);
 assert.equal(rows.find(r=>r.node.id==="gate")?.branches[0].index,1);
 assert.deepEqual(rows.flatMap(r=>[r.next?.id,...r.branches.map(b=>b.edge.id)]).filter(Boolean).sort(),edges.map(e=>e.id));
});
