import test from "node:test";
import assert from "node:assert/strict";
import {failureMessage,patchRejected} from "../src/bpmn/decision-model.ts";

test("local rejection differs from an uncertain gateway response",()=>{
 assert.equal(patchRejected("bpmn-agent-patch-invalid"),true);
 assert.match(failureMessage("bpmn-agent-patch-invalid"),/Ответ получен/);
 assert.match(failureMessage("bpmn-agent-patch-hash"),/отпечаток/);
 assert.match(failureMessage("bpmn-agent-patch-scope"),/пределы/);
 assert.equal(patchRejected("model-gateway-http-502"),false);
 assert.equal(patchRejected(null),false);
 assert.equal(patchRejected("bpmn-agent-patch-source"),false);
});

test("collective failures distinguish fresh rejections from ambiguous old errors",()=>{
 assert.match(failureMessage("bpmn-collective-contract"),/точную причину/);
 assert.equal(patchRejected("bpmn-collective-contract"),false);
 assert.equal(patchRejected("bpmn-collective-stored-opinion"),false);
 assert.equal(patchRejected("bpmn-collective-reply-rationale"),true);
 assert.match(failureMessage("bpmn-collective-reply-rationale"),/240/);
 assert.match(failureMessage("bpmn-collective-reply-count"),/отдельный ответ/);
});

test("review diagnostics distinguish check errors",()=>{
 for(const cause of ["unknown","duplicate","status","length","reason","shape","id","fields"]){
   const code="bpmn-collective-reply-checks-"+cause;
   assert.ok(patchRejected(code));
   assert.match(failureMessage(code),/проверк|checks/i);
 }
});
