import {test} from "node:test";
import assert from "node:assert/strict";
import {retrySummary,preflightGuidance,exitGuidance} from "../src/bpmn/retry-guidance.ts";
import {failureMessage} from "../src/bpmn/decision-model.ts";
test("CALC7 legacy failure and classified diagnostics",()=>{
 const prefix="model-gateway-http-502-codex-adapter-http-502-codex-exit-";
 assert.match(failureMessage(prefix+"error"),/не сохранила/);
 assert.match(failureMessage(prefix+"quota-1"),/лимит/);
 assert.match(failureMessage(prefix+"network-n2"),/−2/);
 assert.equal(exitGuidance(prefix+"sensitive-2"),"");
 assert.match(retrySummary({technical:1,content:2,contentLimit:3,preflight:""}),/2 из 3.*сбои · 1/);
 assert.match(preflightGuidance("integration-adapter-login"),/login status/);
 assert.equal(preflightGuidance("unknown"),"");
});
import {adapterStopped} from "../src/bpmn/story-context.ts";
import type {Work} from "../src/bpmn/runtime-api.ts";
test("only a confirmed local exit permits changing context on an old run",()=>{
 const w={kind:"AGENT",state:"UNKNOWN",attempts:3,failureCode:"model-gateway-http-502-codex-adapter-http-502-codex-exit-error"} as Work;
 assert.equal(adapterStopped(w),true);
 assert.equal(adapterStopped({...w,state:"CLAIMED"}),false);
 assert.equal(adapterStopped({...w,failureCode:"model-gateway-http-502"}),false);
});
