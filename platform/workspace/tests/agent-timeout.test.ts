import {test} from "node:test";
import assert from "node:assert/strict";
import {configurationOpen,changePolicy} from "../src/bpmn/story-context.ts";
import type {Work} from "../src/bpmn/runtime-api.ts";

test("only confirmed adapter stops allow changing deadlines on an interrupted task",()=>{
 const w={kind:"AGENT",state:"UNKNOWN",attempts:1,failureCode:"model-gateway-http-504-codex-adapter-http-504-codex-timeout"} as Work;
 assert.ok(configurationOpen("ENABLED",[w]));
 assert.equal(configurationOpen("ENABLED",[{...w,failureCode:"model-gateway-timeout"}]),false);
 assert.equal(configurationOpen("ENABLED",[{...w,state:"CLAIMED"}]),false);
 const p=changePolicy({contextMode:"COMPACT",strategy:"OBJECT",mcpReads:"16"},"stageTimeouts","test-plan=900");
 assert.equal(p.stageTimeouts,"test-plan=900");
 assert.equal(p.mcpReads,"16");
});

import {failureMessage} from "../src/bpmn/decision-model.ts";
test("incomplete draft reports only missing fields",()=>{
 const message=failureMessage("bpmn-assembly-object-missing-summary-apichange-nodes");
 assert.match(message,/описание, тип изменения API, пункты документа/);
 assert.doesNotMatch(message,/заголовок/);
});
