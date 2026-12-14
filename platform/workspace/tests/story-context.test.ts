import test from "node:test";
import assert from "node:assert/strict";
import {changePolicy,contextSummary} from "../src/bpmn/story-context.ts";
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
