import {test} from "node:test";
import assert from "node:assert/strict";
import {simulateCapacity,defaults} from "../src/bpmn/capacity.ts";
const step={low:0,high:2,human:false,unit:100};
const c={...defaults,runs:2,failure:0};
test("FIFO pages share GPU, independent slots remove waiting",()=>{
 const a=simulateCapacity([step],c,"high");
 assert.equal(a.end,240);assert.equal(a.waitGpu,180);assert.equal(a.tokens,400);
 assert.equal(simulateCapacity([step],{...c,gpu:2},"high").end,120);
 assert.equal(simulateCapacity([step],c,"low").calls,0);
 const b=simulateCapacity([{...step,human:true,high:0}],{...c,people:1},"high");
 assert.equal(b.waitHuman,600);assert.equal(b.end,1200);assert.equal(b.calls,0);
});
test("retry exhaustion stops each job without reaching later tasks",()=>{
 const a=simulateCapacity([step,step],{...c,failure:100},"high");
 assert.equal(a.calls,4);assert.equal(a.stopped,a.runs);
 assert.deepEqual(simulateCapacity([step],defaults,"high"),simulateCapacity([step],defaults,"high"));
 assert.throws(()=>simulateCapacity([step],{...c,gpu:0},"low"));
 assert.throws(()=>simulateCapacity([{...step,high:100000}],c,"high"));
});
