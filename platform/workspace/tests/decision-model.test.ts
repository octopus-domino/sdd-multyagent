import test from "node:test";
import assert from "node:assert/strict";
import {decisionModel,decisionFeedback,readableAnswer,readableFeedback,nextTurn} from "../src/bpmn/decision-model.ts";
const issue={target:"REQ_WEB",observation:"Срок поставки",recommendation:"Включить UI",severity:"BLOCKER",id:"qa-1",sourceTaskId:"qa",from:"qa",to:"analyst"};
const policy="analyst;architect,qa;2";
const plan={taskId:"1",activityId:"p",kind:"SERVICE",operation:"collective.plan",state:"COMPLETE",assignee:"",actor:null,inputSha256:"hash",inputs:{artifact:"raw"},result:{reviewAction:"HUMAN",_sdd:{artifactType:"requirements",collectivePolicy:policy,issues:[issue,{...issue,id:"architect-1",from:"architect"},{...issue,id:"qa-2",severity:"MAJOR"}]}}};
test("group repeated blockers, retain technical issues, isolate revisions",()=>{
 const view=decisionModel([plan],"raw","requirements",policy);
 assert.equal(view.groups.length,1);assert.equal(view.groups[0].items.length,2);
 assert.equal(view.technical.length,1);
 assert.equal(decisionFeedback(view.groups,{}),"");
 assert.match(decisionFeedback(view.groups,{[view.groups[0].key]:"Включить UI"}),/qa-1, architect-1/);
 assert.equal(decisionModel([plan],"changed","requirements",policy).ready,false);
});
test("different decisions on a single object stay separate",()=>{
 const decisions=["SCOPE","RISK"].map(topic=>({...issue,topic}));
 const row={...plan,result:{...plan.result,_sdd:{...plan.result._sdd,decisions}}};
 assert.equal(decisionModel([row],"raw","requirements",policy).groups.length,2);
});
test("render legacy JSON and embedded discussion as prose",()=>{
 const raw=JSON.stringify({schemaVersion:"sdd-collective-opinion-1",summary:"Вывод",findings:[issue]});
 for(const text of [readableAnswer(raw),readableFeedback("Синтез: "+raw+" Конец")]){
  assert.match(text,/Вывод/);assert.match(text,/Включить UI/);assert.doesNotMatch(text,/schemaVersion/);
 }
});
test("resume only an exact completed team prefix",()=>{
 const row={role:"architect",state:"COMPLETE" as const,question:"q",evidence:{mode:"TEAM_DISCUSSION"},artifactSha256:"sha",answer:"a",createdAt:"",id:"1"};
 assert.equal(nextTurn([row],["architect","qa"],"q"),1);
 assert.equal(nextTurn([row],["architect","qa"],"other"),0);
 assert.equal(nextTurn([{...row,state:"UNKNOWN"}],["architect","qa"],"q"),0);
});

import {priorAnswer} from "../src/bpmn/decision-model.ts";
test("never offer an unrelated answer for DOCUMENT or a different stage",()=>{
 const replies=[{type:"requirements",taskId:"a",actor:"human",role:"lead",answer:"raw",artifactSha256:"hash",
  decisions:[{target:"DOCUMENT",topic:"UI",answer:"first\nsecond"}]}];
 assert.equal(priorAnswer(replies,"requirements","DOCUMENT","UI")?.answer,"first\nsecond");
 assert.equal(priorAnswer(replies,"requirements","DOCUMENT","COST"),undefined);
 assert.equal(priorAnswer(replies,"implementation-plan","DOCUMENT","UI"),undefined);
 assert.equal(priorAnswer(replies,"requirements","DOCUMENT"),undefined);
});
