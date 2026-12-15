import {test} from "node:test";
import assert from "node:assert/strict";
import {compareStages} from "../src/bpmn/cost-comparison.ts";

test("match by stage and omit incomplete deltas",()=>{
 const a={stage:"api",calls:3,tokens:300,unknown:0};
 assert.equal(compareStages([a],[{...a,tokens:800}])[0].delta,-500);
 for(const other of [{...a,unknown:1},{...a,calls:0},{...a,stage:"code"}]){
   assert.equal(compareStages([a],[other])[0].delta,null);
 }
 assert.throws(()=>compareStages([a],[a,a]));
 assert.throws(()=>compareStages([a],[{...a,tokens:-1}]));
});
