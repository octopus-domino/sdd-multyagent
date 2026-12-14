import test from "node:test";
import assert from "node:assert/strict";
import {businessRoute,type RouteNode,type RouteEdge} from "../src/bpmn/business-route.ts";
const n=(id:string,type:string,kind="",operation=""):RouteNode=>({id,type:"bpmn:"+type,name:id,kind,role:"analyst",operation,output:""});
const e=(id:string,from:string,to:string,name=""):RouteEdge=>({id,from,to,name});
test("linear technical operation is collapsed but its exact path is retained",()=>{
 const nodes=[n("start","StartEvent"),n("draft","ServiceTask","AGENT"),n("validate","ServiceTask","SERVICE","artifact.validate"),n("review","UserTask","HUMAN"),n("end","EndEvent")];
 const edges=[e("a","start","draft"),e("b","draft","validate"),e("c","validate","review"),e("d","review","end")];
 const route=businessRoute(nodes,edges);
 assert.deepEqual(route.map(x=>x.id),["start","draft","review","end"]);
 assert.deepEqual(route[1].links,[{target:"review",label:"Далее",edgeIds:["b","c"],automatic:["validate"]}]);
 assert.equal(businessRoute(nodes,edges,true).length,5);
});
test("branches, return loops, milestones and disconnected nodes remain visible",()=>{
 const nodes=[n("start","StartEvent"),n("draft","ServiceTask","AGENT"),n("gate","ExclusiveGateway"),n("save","ServiceTask","SERVICE","kaneo.task.publish"),n("end","EndEvent"),n("orphan","ServiceTask","SERVICE")];
 const edges=[e("a","start","draft"),e("b","draft","gate"),e("c","gate","save","Да"),e("d","gate","draft","Доработка"),e("e","save","end")];
 const route=businessRoute(nodes,edges);
 assert.equal(route.length,6);assert.deepEqual(route.find(x=>x.id==="gate")?.links.map(x=>x.target),["save","draft"]);
 assert.equal(route.find(x=>x.id==="orphan")?.reachable,false);
});
test("stage handoffs are visible even when technical operations are collapsed",()=>{
 const steps=[n("start","StartEvent"),n("incoming","ServiceTask","SERVICE","stage.receive"),
  n("register","ServiceTask","SERVICE","stage.register"),n("end","EndEvent")];
 const edges=[e("1","start","incoming"),e("2","incoming","register"),e("3","register","end")];
 assert.deepEqual(businessRoute(steps,edges).map(x=>x.id),steps.map(x=>x.id));
});
