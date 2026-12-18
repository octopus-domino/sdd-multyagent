import {test} from "node:test";
import assert from "node:assert/strict";
import type {StageSnapshot,Route,Usage,Work} from "../src/bpmn/runtime-api.ts";
import {stageView,duration} from "../src/bpmn/stage-overview.ts";
import {methodLibrary} from "../src/bpmn/method-library.ts";

const stages=Object.keys(methodLibrary);
const route:Route={steps:stages.flatMap(stage=>["a","b"].map(key=>({
 id:key+stage,artifactType:stage,operation:"agent.execute",kind:"AGENT",role:"developer",assignee:"",name:"Подготовка"
}))),edges:[]};
const task=(id:string):Work=>({taskId:id,activityId:id+"code",operation:"agent.execute",kind:"AGENT",
 state:"COMPLETE",assignee:"",actor:null,attempts:2,inputSha256:"",inputs:{},result:{}});
const usage=(taskKey:string):Usage=>({taskKey,stage:"code",operation:"agent.execute",role:"developer",model:"model",
 input:80,output:20,cached:40,calls:1});
function data(){
 return {route,work:[task("a"),task("b")],observations:["a","b"].map((id,i)=>({
 taskId:id,taskKey:id+"-key",state:"COMPLETE",attempts:2,startMs:1000+i*500,endMs:2000+i*500})),
 passport:{usage:[usage("a-key"),{...usage("a-key"),operation:"artifact.part"},usage("b-key"),
 {...usage(""),input:null,output:null,cached:null},{...usage("x"),stage:"api"}]}} as StageSnapshot;
}
test("plans follow all 16 route stages without fabricating activity",()=>{
 assert.equal(stages.length,16);
 for(const stage of stages){
  const v=stageView(route,stage);
  assert.equal(v.rows.length,2);
  assert.equal(v.work.length,0);
  assert.equal(v.elapsed,undefined);
 }
});
test("same operation IDs, pages and old unbound usage count once; cache is inside input",()=>{
 const v=stageView(route,"code",data());
 assert.deepEqual(v.rows.map(r=>r.usage.length),[2,1]);
 assert.equal(v.unbound.length,1);
 assert.deepEqual(v.metrics,{calls:4,input:240,output:60,cached:120,missing:1});
 assert.equal(v.retries,2);
 assert.equal(v.elapsed,1500);
 assert.equal(duration(61000),"1 мин 1 с");
});
test("a change between snapshot reads suppresses inconsistent times",()=>{
 const d=data();d.observations[0].state="CLAIMED";
 const v=stageView(route,"code",d);
 assert.equal(v.elapsed,undefined);
 assert.equal(v.rows[0].ms,undefined);
 assert.equal(v.metrics.calls,4);
});
test("legacy work without BPMN steps uses recorded artifact type, preserves failure",()=>{
 const d=data();d.work[0].result={_sdd:{artifactType:"code"},verdict:"FAIL"};
 const v=stageView(undefined,"code",d);
 assert.equal(v.failed.length,1);
 assert.equal(v.rows.length,1);
 assert.equal(v.unbound.length,2);
});
test("unassigned Sandbox stays visible without charging it to development",()=>{
 const d=data();
 const r={...route,steps:[...route.steps,{...route.steps[0],id:"sandbox",kind:"SERVICE",operation:"sandbox.test",artifactType:""}]};
 d.work.push({...task("test"),activityId:"sandbox",operation:"sandbox.test",kind:"SERVICE",result:{verdict:"FAIL"}});
 const common=stageView(r,"",d);
 assert.equal(common.failed.length,1);
 assert.equal(common.rows[0].step?.operation,"sandbox.test");
 assert.equal(stageView(r,"code",d).failed.length,0);
});
