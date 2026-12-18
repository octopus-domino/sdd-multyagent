import {test} from "node:test";
import assert from "node:assert/strict";
import {contextSummary} from "../src/bpmn/story-context.ts";
import type {Work} from "../src/bpmn/runtime-api.ts";

test("accepted library separates access from delivered data and skips reused and legacy receipts",()=>{
 const make=(taskId:string,role:string,extra:object={},meta:object={})=>({
  taskId,state:"COMPLETE",result:{_sdd:{artifactType:"automated-tests",...meta,inference:{context:{
   role,productSnapshot:"abc",productAccess:"READ_ONLY",productStages:["requirements","code","api"],
   productDelivered:["code","draft","catalog"],originalBytes:100,requestBytes:80,indexedNodes:1,...extra
  }}}}
 }) as unknown as Work;
 const a=make("a","sdet");
 const rows=contextSummary([a,a,make("b","qa",{productDelivered:[]}),make("c","developer",{productAccess:"INLINE_ONLY"}),
  make("legacy","qa",{productSnapshot:undefined}),make("reuse","qa",{}, {reusedOpinionTaskId:"b"})]).library;
 assert.equal(rows.length,3);
 assert.deepEqual(rows[0].delivered,["code"]);
 assert.equal(rows[1].snapshot,rows[0].snapshot);
 assert.deepEqual(rows[1].delivered,[]);
 assert.equal(rows[1].available.length,3);
 assert.deepEqual(rows[2].available,[]);
});
