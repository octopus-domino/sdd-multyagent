import {test} from "node:test";
import assert from "node:assert/strict";
import {activeConsultation,splitWork} from "../src/bpmn/runtime-work.ts";
import type {Work,Route} from "../src/bpmn/runtime-api.ts";
const base:Work={taskId:"a",activityId:"review",operation:"human.review",kind:"HUMAN",assignee:"analyst-reviewer",state:"PENDING",inputs:{artifact:"{}"},inputSha256:"sha",result:{},actor:null};
const route:Route={steps:[{id:"review",name:"Review",kind:"HUMAN",role:"analyst",operation:"human.review",artifactType:"requirements",assignee:"analyst-reviewer"},{id:"agent",name:"Agent",kind:"AGENT",role:"architect",operation:"agent.review",artifactType:"requirements",assignee:"worker"}],edges:[]};
test("duplicate snapshots yield only one consultation and historical work never opens it",()=>{
 const history={...base,taskId:"old",state:"COMPLETE"};
 for(let i=0;i<20;i++){
  const rows=[history,...Array.from({length:i+1},()=>({...base}))];
  assert.equal(splitWork(rows).current.length,1);
  assert.equal(splitWork(rows).history.length,1);
  assert.equal(activeConsultation(rows,route,"analyst-reviewer")?.work.taskId,"a");
 }
 assert.equal(activeConsultation([history],route,"analyst-reviewer"),null);
 assert.equal(activeConsultation([base],route,"operator"),null);
 assert.equal(activeConsultation([base,{...base,taskId:"b"}],route,"analyst-reviewer"),null);
});
