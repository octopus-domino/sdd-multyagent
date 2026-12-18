import test from "node:test";
import assert from "node:assert/strict";
import {configurationOpen,stageCosts,budgetPause,budgetTotals,changePolicy,contextSummary} from "../src/bpmn/story-context.ts";
import type {Work} from "../src/bpmn/runtime-api.ts";

test("the BPMN policy clears stale overrides when changing modes",()=>{
 const active=changePolicy({},"contextMode","COMPACT");
 assert.equal(active.verifyChanges,"true");
 const pinned=changePolicy(active,"fullStages","code,api");
 assert.equal(pinned.fullStages,"code,api");
 assert.equal(changePolicy(pinned,"contextMode","FULL").fullStages,undefined);
 assert.deepEqual(changePolicy(pinned,"contextMode","LEGACY"),{});
});
test("a reused review, an unknown attempt and a duplicate snapshot do not inflate model call size",()=>{
 const context={originalBytes:4000,requestBytes:3100,indexedNodes:2};
 const row=(taskId:string,state:string,meta:object)=>({taskId,state,operation:"collective.review",result:{_sdd:{inference:{context},...meta}}} as Work);
 const done=row("a","COMPLETE",{});
 const result=contextSummary([done,done,row("b","UNKNOWN",{}),row("c","COMPLETE",{reusedOpinionTaskId:"a"})]);
 assert.equal(result.bytes,3100);
 assert.equal(result.indexed,2);
 assert.equal(result.calls.length,1);
 assert.equal(result.reused,1);
});
test("completed pin provides the run policy independently of edits to other drafts",()=>{
 const pin={operation:"knowledge.pin",taskId:"a",state:"COMPLETE",result:{_sdd:{storySettings:{contextMode:"FULL"}}}} as Work;
 assert.equal(contextSummary([pin]).policy?.contextMode,"FULL");
 assert.equal(contextSummary([{...pin,state:"UNKNOWN"}]).policy,undefined);
});

import {reviewRounds} from "../src/bpmn/story-context.ts";
test("review counts are bound to a single completed plan and producer",()=>{
 const row=(taskId:string,meta:object)=>({taskId,state:"COMPLETE",operation:"collective.review",result:{_sdd:{producerTaskId:"p",inference:{},...meta}}} as Work);
 const plan={taskId:"plan",state:"COMPLETE",operation:"collective.plan",result:{reviewAction:"HUMAN",_sdd:{producerTaskId:"p",reviewTaskIds:["a","a","b","c"]}}} as Work;
 const result=reviewRounds([row("a",{}),row("b",{reusedOpinionTaskId:"old"}),row("c",{producerTaskId:"z"}),plan]);
 assert.equal(result[0].fresh,1);
 assert.equal(result[0].reused,1);
 assert.equal(result[0].integrate,false);
});
test("shadow size does not count as a second call and full mode clears graph selection",()=>{
 const settings=changePolicy({contextMode:"COMPACT"},"strategy","SHADOW");
 assert.equal(changePolicy(settings,"contextMode","FULL").strategy,undefined);
 const context={strategy:"SHADOW",originalBytes:4000,baselineBytes:3100,candidateBytes:2100,requestBytes:3100,indexedNodes:0};
 const row={taskId:"a",state:"COMPLETE",operation:"collective.review",result:{_sdd:{inference:{context}}}} as Work;
 const result=contextSummary([row]);
 assert.equal(result.bytes,3100);
 assert.equal(result.calls.length,1);
 assert.equal(result.calls[0].candidateBytes,2100);
});
test("expansion is opt-in and its cost stays visible",()=>{
 const settings=changePolicy({contextMode:"COMPACT",strategy:"GRAPH"},"expand","true");
 assert.equal(changePolicy(settings,"strategy","SHADOW").expand,undefined);
 const context={originalBytes:5000,requestBytes:3500,indexedNodes:2,expansionBytes:4300};
 const row={taskId:"a",state:"COMPLETE",operation:"collective.review",result:{_sdd:{inference:{context}}}} as Work;
 assert.equal(contextSummary([row,row]).bytes,7800);
});
test("budget counts measured input once, and only paused agents can be released",()=>{
 const data={role:"qa",model:null,operation:"collective.review",stage:"api",input:800,output:200,cached:500,calls:1};
 assert.deepEqual(budgetTotals([data,{...data,input:null,output:null}]),{total:1000,unknown:1,stages:[["api",1000]]});
 const pending={state:"PENDING",kind:"AGENT",failureCode:"story-token-limit"} as Work;
 assert.equal(budgetPause(pending),true);
 assert.equal(budgetPause({...pending,state:"CLAIMED"}),false);
 assert.equal(budgetPause({...pending,failureCode:"bpmn-agent-patch-invalid"}),false);
});
test("stage comparisons separate projected bytes, billed volume and unknown coverage",()=>{
 const context={originalBytes:5000,requestBytes:3500,indexedNodes:2,expansionBytes:4300,baselineBytes:5000,candidateBytes:3500};
 const row={taskId:"a",state:"COMPLETE",operation:"collective.review",result:{_sdd:{artifactType:"api",inference:{context}}}} as Work;
 const usage={role:"qa",model:null,operation:"collective.review",stage:"api",input:800,output:200,cached:500,calls:1};
 const [api,code]=stageCosts([row,row],[usage,{...usage,operation:"context.expand"}],["api","code"]);
 assert.equal(api.sentBytes,7800);
 assert.equal(api.tokens,2000);
 assert.equal(api.expanded,1);
 assert.equal(api.paired,1);
 assert.equal(code.paired,0);
});

test("assembly bytes include completed batches only once after resume",()=>{
 const context={originalBytes:4000,requestBytes:3100,indexedNodes:2,objectCount:4,partBytes:1200,
  partCalls:2,partCount:10,resumedParts:8,expansionBytes:100,baselineBytes:3500,candidateBytes:3100};
 const row={taskId:"a",operation:"agent.execute",state:"COMPLETE",result:{_sdd:{artifactType:"code",inference:{context}}}} as unknown as Work;
 const result=contextSummary([row,row]);
 assert.equal(result.bytes,4400);
 assert.equal(result.calls[0].resumedParts,8);
 assert.equal(stageCosts([row,row],[],["code"])[0].sentBytes,4400);
});

test("memory editor is available after a confirmed CALC6 rejection but not uncertain work",()=>{
 const w={kind:"AGENT",state:"UNKNOWN",attempts:2,failureCode:"bpmn-assembly-invalid"} as Work;
 assert.equal(configurationOpen("ENABLED",[w]),true);
 assert.equal(configurationOpen("READY",[{...w,failureCode:"bpmn-assembly-part-keys"}]),true);
 assert.equal(configurationOpen("ENABLED",[{...w,failureCode:"lease-expired"}]),false);
 assert.equal(configurationOpen("ENABLED",[{...w,kind:"SERVICE"}]),false);
 assert.equal(configurationOpen("ENABLED",[w,{...w,state:"CLAIMED"}]),false);
 assert.equal(configurationOpen("INCOMPATIBLE",[w]),false);
 assert.equal(configurationOpen("ENABLED",[{...w,kind:"HUMAN",state:"PENDING"}]),true);
});
test("exchange counters exclude retries, replay and source text",()=>{
 const context={originalBytes:800,requestBytes:500,indexedNodes:2,role:"developer",graphRows:5,graphSavedBytes:98,graphOperations:3,graphUpdates:2,modelChanges:["secret"]};
 const row=(taskId:string,state:string,meta:object)=>({taskId,state,operation:"agent.rework",result:{_sdd:{artifactType:"code",inference:{context},...meta}}} as Work);
 const done=row("a","COMPLETE",{});
 const result=contextSummary([done,done,row("b","UNKNOWN",{}),row("c","COMPLETE",{reusedOpinionTaskId:"a"})]);
 assert.deepEqual(result.graphExchange,[{task:"a",type:"code",role:"developer",graphRows:5,graphSavedBytes:98,graphOperations:3,graphUpdates:2}]);
});

import {costGroups} from "../src/bpmn/story-context.ts";
test("review repeats require one task, averages exclude missing samples",()=>{
 const a={stage:"code",role:"qa",model:"m",operation:"collective.review",calls:1,input:30,cached:20,output:5};
 const data=[a,a,{...a,taskKey:"x"},{...a,taskKey:"x",input:null},{...a,taskKey:"y",model:"other"}];
 assert.equal(costGroups(data,true).length,1);
 assert.equal(costGroups(data,true)[0].calls,2);
 assert.equal(costGroups(data).length,2);
 assert.equal(costGroups(data)[0].average,35);
});

test("repeat ledger joins all parts and retries across profiles but never unrelated task keys",()=>{
 const a={stage:"code",role:"developer",model:"m",operation:"agent.execute",calls:1,input:30,cached:20,output:5,taskKey:"same"};
 const groups=costGroups([a,{...a,model:"next",dispatchReason:"OPERATOR_RETRY"},{...a,operation:"artifact.part"},{...a,taskKey:"other"}],true);
 assert.equal(groups.length,1);
 assert.equal(groups[0].calls,3);
 assert.equal(groups[0].items[1].dispatchReason,"OPERATOR_RETRY");
});

import {resumeBudgets,memorySaveError} from "../src/bpmn/story-context.ts";
import type {Usage as MeterRow} from "../src/bpmn/runtime-api.ts";
test("CALC8 counts all three portions, prior tasks and cached input exactly once",()=>{
 const sample=(taskKey:string,stage:string,input:number|null)=>({taskKey,stage,input,output:1000,cached:50000,calls:1} as MeterRow);
 const rows=[...Array.from({length:3},()=>sample("current","automated-tests",119000)),
  sample("previous","automated-tests",339000),sample("other","code",200000)];
 const settings={operationBudget:"350000",stageBudget:"700000",storyBudget:"4000000"};
 const check=(limits:Record<string,string>)=>resumeBudgets(rows,"current","automated-tests",limits);
 assert.deepEqual(check(settings).map(r=>[r.total,r.blocked,r.suggested]),[[360000,true,500000],[700000,true,1000000],[901000,false,undefined]]);
 assert.ok(check({...settings,operationBudget:"500000",stageBudget:"1000000"}).every(r=>!r.blocked));
 rows.push(sample("other","code",null));
 assert.deepEqual(check(settings).map(r=>r.unknown),[0,0,1]);
 assert.equal(check(settings)[2].suggested,undefined);
 assert.ok(check({}).every(r=>!r.blocked));
 assert.equal(resumeBudgets(rows,undefined,undefined,settings)[0].available,false);
 assert.match(memorySaveError("operation-token-limit")!,/задание/);
 assert.notEqual(memorySaveError("missing-token-usage"),memorySaveError("story-token-limit"));
 assert.equal(memorySaveError("other"),undefined);
});

test("task components use separate ceilings and never double-count the cached input",()=>{
 const row={taskKey:"t",stage:"code",input:8000,cached:7000,output:90,calls:1} as MeterRow;
 const settings={freshBudget:"1001",cacheBudget:"7000",outputBudget:"100"};
 const result=resumeBudgets([row,{...row,taskKey:"other"}],"t","code",settings);
 assert.equal(result[0].total,8090);
 assert.deepEqual(result.slice(3).map(r=>[r.total,r.blocked]),[[1000,false],[7000,true],[90,false]]);
 assert.deepEqual(resumeBudgets([{...row,cached:null}],"t","code",settings).slice(3).map(r=>r.unknown),[1,1,0]);
});

test("stage reserves protect only unspent allocations outside the current stage",()=>{
 const calls=[{stage:"api",taskKey:"x",input:1900,output:100,calls:1},{stage:"code",taskKey:"y",input:900,output:100,calls:1}] as MeterRow[];
 const result=(storyBudget:string)=>resumeBudgets(calls,"y","code",{storyBudget,stageReserves:"api=3000,code=1000"})[2];
 assert.equal(result("5000").reserve,2000);
 assert.equal(result("5000").blocked,false);
 assert.equal(result("4999").blocked,true);
});
