import test from "node:test";
import assert from "node:assert/strict";
import type {Detail} from "../src/bpmn/runtime-api";
import {reworkHistory} from "../src/bpmn/rework.ts";

test("Match checks to the exact stage and revision, measurements to the work order",()=>{
 const data={work:[
  {state:"COMPLETE",taskId:"a",result:{_sdd:{artifactType:"code",artifactSha256:"x",inference:{rework:{rows:[{}],deltaBytes:40,fullBytes:20,taskKey:"t"}}}}},
  {state:"COMPLETE",operation:"artifact.validate",result:{_sdd:{artifactType:"code",artifactSha256:"x"},verdict:"FAIL"}},
  {state:"COMPLETE",operation:"artifact.validate",result:{_sdd:{artifactType:"code",artifactSha256:"y"},verdict:"PASS"}},
  {state:"COMPLETE",operation:"artifact.validate",result:{_sdd:{artifactType:"api",artifactSha256:"x"},verdict:"PASS"}},
  {state:"COMPLETE",taskId:"b",result:{_sdd:{artifactType:"code",artifactSha256:"y",inference:{rework:{rows:[{}],partial:true,deltaBytes:10,fullBytes:100}}}}}
 ],passport:{usage:[{taskKey:"t",output:12},{taskKey:"t",output:null},{taskKey:"s",output:20}]}} as unknown as Detail;
 const [current,previous]=reworkHistory(data);
 assert.equal(current.verdict,undefined);
 assert.equal(current.output,null);
 assert.equal(current.estimate,null);
 assert.equal(previous.verdict,"FAIL");
 assert.equal(previous.estimate,-5);
 assert.equal(previous.output,12);
 assert.equal(previous.incomplete,true);
});
