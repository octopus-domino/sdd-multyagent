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
