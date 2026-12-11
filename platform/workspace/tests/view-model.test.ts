import test from "node:test";
import assert from "node:assert/strict";
import {allowedActions,currentQA,lineDiff,previousDraft,activeRole} from "../src/view-model.ts";
import type {Identity,Summary,Draft,Decision} from "../src/types.ts";

const identity=(id:string,...permissions:string[]):Identity=>({id,scope:"demo",permissions,roles:[],workerEnabled:true,
  steps:[{id:"requirements",role:"analyst",stage:"DESIGN",inputs:[]}]});
const summary=(decisions:Decision[]=[],overrides:Partial<Summary>={}):Summary=>({id:"run",storyId:"US",version:8,status:"WAITING_HUMAN",step:0,stage:"IMPLEMENT",attempts:5,
  snapshotSha256:"a".repeat(64),workflowSha256:"b".repeat(64),architectureReviewRequired:true,decisions,...overrides});
const qa=(decision:"QA_PASS"|"QA_FAIL",snapshot="a".repeat(64)):Decision=>({stage:"IMPLEMENT",actor:"qa",decision,snapshotSha256:snapshot,receiptId:"receipt"});
const draft=(stepId:string,attempt:number):Draft=>({stepId,attempt,role:"analyst",stage:"DESIGN",content:"draft",sha256:"hash",modelRevision:"1",modelSha256:"m",contractSha256:"c"});

test("IT lead cannot approve without QA pass on current snapshot",()=>{
  const lead=identity("lead","gate:IMPLEMENT");
  assert.deepEqual(allowedActions(lead,summary(),"author"),["REWORK"]);
  assert.deepEqual(allowedActions(lead,summary([qa("QA_PASS","c".repeat(64))]),"author"),["REWORK"]);
  assert.deepEqual(allowedActions(lead,summary([qa("QA_PASS")]),"author"),["APPROVE","REWORK"]);
});
test("negative QA and independent actor",()=>{
  assert.equal(currentQA(summary([qa("QA_PASS"),qa("QA_FAIL")]))?.decision,"QA_FAIL");
  assert.deepEqual(allowedActions(identity("qa","qa:IMPLEMENT"),summary([qa("QA_FAIL")]),"author"),["QA_FAIL"]);
  assert.deepEqual(allowedActions(identity("qa","gate:IMPLEMENT"),summary([qa("QA_PASS")]),"author"),["REWORK"]);
});
test("creator cannot approve and running is not a gate",()=>{
  assert.deepEqual(allowedActions(identity("author","gate:DESIGN"),summary([],{stage:"DESIGN"}),"author"),[]);
  assert.deepEqual(allowedActions(identity("lead","gate:IMPLEMENT"),summary([],{status:"RUNNING"}),"author"),[]);
});
test("architecture role is not PR approver",()=>{
  assert.deepEqual(allowedActions(identity("architect","gate:DESIGN"),summary([qa("QA_PASS")]),"author"),[]);
  assert.deepEqual(allowedActions(identity("architect","gate:DESIGN"),summary([],{stage:"DESIGN"}),"author"),["APPROVE","REWORK"]);
});
test("diff preserves both source versions",()=>{
  const changes=lineDiff("alpha\nold\nomega","alpha\nnew\nomega");
  assert.ok(changes);
  assert.deepEqual(changes.map(x=>x.kind),["same","remove","add","same"]);
  assert.equal(changes.filter(x=>x.kind!=="add").map(x=>x.text).join("\n"),"alpha\nold\nomega");
  assert.equal(changes.filter(x=>x.kind!=="remove").map(x=>x.text).join("\n"),"alpha\nnew\nomega");
  assert.equal(lineDiff("a\n".repeat(401),"b"),null);
});
test("only preceding version of same artifact",()=>{
  const old=draft("requirements",1), current=draft("requirements",5);
  assert.equal(previousDraft([old,draft("architecture",4),current],current),old);
  assert.equal(previousDraft([old,current],old),undefined);
});
test("active role is not fabricated",()=>{
  const me=identity("reader","read");
  assert.equal(activeRole(me,{status:"RUNNING",step:0}),"Аналитик");
  assert.equal(activeRole(me,{status:"WAITING_HUMAN",step:0}),"—");
  assert.equal(activeRole(me,{status:"COMPLETE",step:99}),"—");
});

test("v3 requires individual approvals before stage gate",()=>{
  const architect=identity("architect","gate:DESIGN");
  for(const phase of ["STORY","ARTIFACT"] as const)assert.deepEqual(allowedActions(architect,summary([],{graphVersion:3,approvalPhase:phase,stage:"DESIGN"}),"author"),[]);
  assert.deepEqual(allowedActions(architect,summary([],{graphVersion:3,approvalPhase:"GATE",stage:"DESIGN"}),"author"),["APPROVE","REWORK"]);
});

test("v4 primary requirements review cannot act as stage gate",()=>{
 const architect=identity("architect","gate:DESIGN");
 assert.deepEqual(allowedActions(architect,summary([],{graphVersion:4,approvalPhase:"REVIEW",stage:"DESIGN"}),"author"),[]);
 assert.deepEqual(allowedActions(architect,summary([],{graphVersion:4,approvalPhase:"GATE",stage:"DESIGN"}),"author"),["APPROVE","REWORK"]);
});
