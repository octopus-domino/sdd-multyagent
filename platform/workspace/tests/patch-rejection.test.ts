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
});
