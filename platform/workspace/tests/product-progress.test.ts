import test from "node:test";
import assert from "node:assert/strict";
import {productProgress} from "../src/bpmn/runtime-work.ts";
import type {Detail} from "../src/bpmn/runtime-api.ts";

function run(){
 const sha="a".repeat(40);
 const types=["code","automated-tests"];
 return {instance:{id:"run",state:"ACTIVE"},artifacts:types.map(type=>({status:"ACCEPTED",revision:{type,version:1,sourceTaskId:type,sha256:type}})),
  work:[...types.map(type=>({taskId:type,state:"COMPLETE",result:{artifact:JSON.stringify({stepId:type,schemaVersion:"1.0",title:"X",summary:"Y",apiChange:"NONE",nodes:[],files:{"Sum.java":"class Sum {}"}})}})),
   {taskId:"c",operation:"git.commit",state:"COMPLETE",result:{headSha:sha,_sdd:{codeSha256:"code",testsSha256:"automated-tests"}}},
   {taskId:"s",operation:"sandbox.test",state:"COMPLETE",result:{verdict:"PASS",receipt:"r",_sdd:{receipt:{runId:"run",commitSha:sha,status:"PASS",receiptId:"r"}}}}
  ]} as unknown as Detail;
}
test("source is readable before release and build evidence follows exact revisions",()=>{
 const d=run();
 assert.equal(productProgress(d).code.files[0][0],"Sum.java");
 assert.equal(productProgress(d).checked,true);
 assert.equal(productProgress(d).release,false);
 d.artifacts[1].revision.sha256="updated";
 assert.equal(productProgress(d).checked,false);
});
test("no invented results from a private draft, stale inputs or an earlier commit",()=>{
 const d=run();
 d.work[2].result.headSha="b".repeat(40);
 assert.equal(productProgress(d).checked,false);
 d.artifacts[1].status="STALE";
 d.artifacts[0].revision.sourceTaskId="absent";
 assert.equal(productProgress(d).tests.accepted,false);
 assert.equal(productProgress(d).code.files.length,0);
 d.work.length=1;
 assert.equal(productProgress(d).verification,"Ещё не запускали");
});
