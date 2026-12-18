import test from "node:test";
import assert from "node:assert/strict";
import {empty,issue,normalize,estimates,walk,scenarioFile,type Choice} from "../src/bpmn/decisions.ts";
import {exportDMN} from "../src/bpmn/dmn.ts";
import type {Route} from "../src/bpmn/runtime-api.ts";

const stages=["code","automated-tests"];
const route:Route={
 steps:[["start","START",""],["create","AGENT","agent.execute"],["validate","SERVICE","artifact.validate"],["gate","GATEWAY",""],["vote","HUMAN","approve"],["end","END",""]]
 .map(([id,kind,operation])=>({id,name:id,operation,kind,role:"",artifactType:"code",assignee:""})),
 edges:[["start","create"],["create","validate"],["validate","gate"],["gate","vote","FAIL"],["gate","end","PASS"],["gate","create","REWORK"],["vote","end"]]
 .map(([from,to,condition=""])=>({from,to,condition}))
};
test("FIRST rejects shadowing and incompatible methods",()=>{
 const r=empty("code","one");
 assert.ok(issue([empty("*","all"),r],stages));
 assert.equal(normalize({...r,method:"BUILD",phase:"REVIEW"},stages).method,"NONE");
 assert.match(exportDMN([r]),/hitPolicy="FIRST"/);
 assert.throws(()=>exportDMN([{...r,id:'"'}]));
});
test("simulation takes one repair and stops on operator action",()=>{
 assert.equal(walk(route,"pass","code").finished,true);
 assert.equal(walk(route,"repair","code").tasks.length,4);
 const fail=walk(route,"fail","code");
 assert.equal(fail.finished,false);
 assert.equal(fail.tasks.at(-1)?.id,"vote");
 assert.equal(walk(route,"pass","code","absent").finished,false);
});
test("no model budget for services or human steps",()=>{
 const tasks=walk(route,"fail","code").tasks;
 const c:Choice={version:1,digest:"",facts:{phase:"CREATE",stage:"code",risk:"HIGH",change:"JAVA"},steps:[],controls:[],rule:{...empty("code","author"),generation:"EXPERT"}};
 const e=estimates(tasks,[c],[],true,500,3);
 assert.deepEqual([e.low,e.high,e.min,e.max,e.human],[1,3,500,1500,1]);
});
test("story overrides are bounded and unique per stage",()=>{
 const item={stage:"code",risk:"HIGH",change:"JAVA"};
 const parse=(...items:unknown[])=>scenarioFile(JSON.stringify({title:"CALC8",stages:items}),stages);
 assert.equal(parse(item).overrides.get("code")?.risk,"HIGH");
 assert.throws(()=>parse(item,item));
 assert.throws(()=>parse({...item,stage:"unknown"}));
});
import {profile,mine,controlsDelta} from "../src/bpmn/process-insights.ts";
import type {Detail,Usage} from "../src/bpmn/runtime-api.ts";
test("weighted estimates exclude missing readings and isolate phases",()=>{
 const usage=[{input:900,output:0,calls:9},{input:500,output:0,calls:1},{input:null,output:null,calls:10}]
 .map(v=>({...v,stage:"code",operation:"agent.execute",role:"developer",model:null,cached:null})) as Usage[];
 assert.equal(profile(usage,route.steps[1],2000).median,100);
 assert.equal(profile(usage,route.steps[1],2000).observed,10);
 assert.equal(profile(usage,route.steps[2],2000).median,2000);
 const m=mine({passport:{usage},work:[]} as unknown as Detail)[0];
 assert.equal(m.missing,10);assert.equal(m.tokens,1400);
});
test("faults stop before subsequent steps and repeated corrections are bounded",()=>{
 for(const fault of ["timeout","length","budget"] as const)assert.equal(walk(route,fault,"code").tasks.length,1);
 assert.equal(walk(route,"repair","code",undefined,3).tasks.length,8);
});
test("pinned draft keeps effective rules in comparison",()=>{
 const c:Choice={version:1,digest:"",facts:{phase:"CREATE",stage:"code",risk:"HIGH",change:"JAVA"},steps:[],controls:["GRAPH"],rule:empty("code","author")};
 const after={...c,version:2,controls:["GRAPH","TRACE"]};
 const forecast=estimates([route.steps[1],route.steps[1]],[after],[],true,100,2,{choices:[c],pages:3,total:6,filled:4});
 assert.deepEqual(forecast.result.map(e=>e.selected?.version),[1,2]);
 assert.match(forecast.result[0].reason,/порций 3/);
 assert.deepEqual(controlsDelta([c],[after])[0].added,["TRACE"]);
});
test("DMN exports lists as unary tests and validates modes",()=>{
 const r={...empty("code","many"),risk:"MEDIUM,HIGH"};
 assert.equal(issue([r],stages,"UNIQUE"),"");
 assert.match(exportDMN([r],"PRIORITY"),/outputValues/);
 assert.match(exportDMN([r],"COLLECT"),/"MEDIUM", "HIGH"/);
 assert.throws(()=>exportDMN([r],"SHELL"));
});
import {configurationOpen} from "../src/bpmn/story-context.ts";
import type {Work} from "../src/bpmn/runtime-api.ts";
test("CALC8 can keep its draft after deterministic rejection only",()=>{
 const w={kind:"AGENT",operation:"collective.integrate",state:"UNKNOWN",attempts:4,failureCode:"bpmn-agent-patch-node-delta"} as Work;
 assert.equal(configurationOpen("ENABLED",[w]),true);
 for(const failureCode of ["bpmn-agent-patch-source","bpmn-agent-patch-unrecognized","model-gateway-timeout"])
  assert.equal(configurationOpen("ENABLED",[{...w,failureCode}]),false);
 assert.equal(configurationOpen("ENABLED",[{...w,state:"CLAIMED"}]),false);
});
test("cost estimates include follow-up pages of the same assignment only",()=>{
 const history=[
  {operation:"agent.execute",taskKey:"same",input:50,calls:1},
  {operation:"artifact.part",taskKey:"same",input:800,calls:4},
  {operation:"artifact.part",taskKey:"other",input:99999,calls:15}
 ].map(x=>({...x,output:0,role:"developer",stage:"code",model:null,cached:null}));
 const p=profile(history,route.steps[1],1);
 assert.equal(p.calls90,5);assert.equal(p.p90,200);
 assert.equal(estimates([route.steps[1]],[],history,true,1,3).max,1000);
});

import {forecast,modelCosts} from "../src/bpmn/process-insights.ts";
import {resumeBudgets} from "../src/bpmn/story-context.ts";
test("order forecast binds pages, excludes incomplete orders and preserves missing measurements",()=>{
 const history=[
  {operation:"agent.execute",taskKey:"1",input:50},{operation:"artifact.part",taskKey:"1",input:200},
  {operation:"agent.execute",taskKey:"2",input:100},{operation:"format.repair",taskKey:"2",input:null}
 ].map(x=>({...x,output:0,role:"developer",stage:"code",model:"m",cached:null,calls:1}));
 const plan=[{task:route.steps[1],high:3,unit:100}];
 const sample=forecast(plan,history,249)!;
 assert.equal(sample.median,250);assert.equal(sample.over,100);assert.equal(sample.incomplete,1);
 assert.deepEqual(sample,forecast(plan,history,249));
 assert.equal(forecast(plan,[],100),undefined);
 const model=modelCosts(history)[0];
 assert.equal(model.tokens,350);assert.equal(model.missing,1);assert.equal(model.repairs,1);
 const check=(limit:string)=>resumeBudgets(history,"1","code",{operationBudget:limit,dispatchReserve:"100"})[0];
 assert.equal(check("449").blocked,true);assert.equal(check("450").blocked,false);
});

import {skillOutcomes} from "../src/bpmn/process-insights.ts";
test("skills are credited only against a matching task, type and digest",()=>{
 const detail={work:[{taskId:"a",state:"COMPLETE",result:{_sdd:{artifactType:"code",artifactSha256:"hash",role:"developer",
  inference:{skillIds:["unit","unit"],practiceVersion:7}}}}],
  artifacts:["hash","wrong"].map(sha256=>({revision:{sourceTaskId:"a",type:"code",sha256},status:"ACCEPTED",controls:[]}))} as unknown as Detail;
 assert.deepEqual(skillOutcomes(detail),[{stage:"code",role:"developer",profile:"",version:7,skill:"unit",count:1,accepted:1,rejected:0,stale:0}]);
});

import {importCompiled} from "../src/bpmn/dmn.ts";
import {risks,changes,phases} from "../src/bpmn/decisions.ts";
test("KIE import checks every input including duplicate, missing and forbidden outputs",()=>{
 const stages=Array.from({length:16},(_,i)=>"stage"+i);
 const cases=stages.flatMap(stage=>phases.flatMap(phase=>risks.flatMap(risk=>changes.map(change=>({
   stage,risk,change,phase,generation:"AUTO",review:phase==="REVIEW"&&risk==="HIGH"?"EXPERT":"AUTO",
   reuse:"SAFE",check:risk==="HIGH"?"AUDIT":"BASE",method:"NONE"
 })))));
 function read(input:unknown[]){return importCompiled(JSON.stringify({schema:"SDD-DMN/1",sha256:"8".repeat(64),cases:input}),stages);}
 const result=read(cases);
 assert.equal(result.policy,"UNIQUE");assert.ok(result.rows.length<8);
 assert.throws(()=>read(cases.slice(1)));
 assert.throws(()=>read([cases[1],...cases.slice(1)]));
 assert.throws(()=>read([{...cases[0],generation:"EXEC"},...cases.slice(1)]));
});

test("the simulator visits each parallel input exactly once and rejects bypasses",()=>{
 const r:Route={steps:["START","TRANSIT","SERVICE","SERVICE","TRANSIT","END"].map((kind,i)=>({
  id:""+i,name:"step"+i,kind,role:"",artifactType:"",assignee:"",operation:kind==="SERVICE"?"read":""})),
  edges:["01","12","13","24","34","45"].map(pair=>({from:pair[0],to:pair[1],condition:""}))};
 const path=walk(r,"pass","code");
 assert.equal(path.finished,true);
 assert.deepEqual(path.tasks.map(t=>t.id),["2","3"]);
 r.edges[4].to="5";
 assert.equal(walk(r,"pass","code").finished,false);
});
