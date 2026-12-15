import {test} from "node:test";
import assert from "node:assert/strict";
import {technicalGroups,type Issue} from "../src/bpmn/decision-model.ts";
import {recoveryState} from "../src/bpmn/service-recovery.ts";
import type {Work} from "../src/bpmn/runtime-api.ts";

test("four reviews with the same action retain every source and share a single choice",()=>{
 const items:Issue[]=["qa","developer","architect","analyst"].map((from,i)=>({
  id:"finding",sourceTaskId:String(i),from,to:"lead",severity:"MAJOR",target:"TASK_RELEASE",
  recommendation:"Проверить серверный комплект до готовности браузера."+" ".repeat(i),
  observation:"Формулировка "+i
 }));
 assert.deepEqual(technicalGroups(items),[items]);
 const first=items[0];
 for(const delta of [{target:"TASK_API"},{severity:"MINOR"},{recommendation:"Дождаться браузерной проверки."},{to:"qa"}])
  assert.equal(technicalGroups([...items,{...first,...delta}]).length,2);
 assert.equal(technicalGroups(items.map(i=>({...i,recommendation:"Исправить"}))).length,4);
});
test("manual recovery is scoped to the uncertain service and journal",()=>{
 const work={state:"UNKNOWN",operation:"artifact.validate",failureCode:"runtime-unavailable-or-invalid"} as Work;
 assert.ok(recoveryState(work).canValidate);
 assert.ok(!recoveryState({...work,failureCode:"bpmn-validation-running"}).canValidate);
 assert.ok(!recoveryState({...work,state:"COMPLETE"}).canValidate);
 const cards={...work,operation:"kaneo.task.createMany"};
 assert.ok(!recoveryState(cards).canResume);
 assert.ok(recoveryState({...cards,result:{_sdd:{effects:[{phase:"START"}]}}}).canResume);
 assert.ok(!recoveryState({...cards,operation:"agent.execute"}).canValidate);
});

import {requiredMessage,missingModelFields} from "../src/bpmn/architecture-model.ts";
test("legacy required findings identify the actual missing keys, not a guessed system",()=>{
 const file=JSON.stringify({systems:[{id:"SYS_A",name:"A"}],services:[{id:"SVC_API",name:"API",systemId:"SYS_A"},{id:"SVC_B",system:"SYS_A"}]});
 const raw=JSON.stringify({files:{"architecture-model.json":file}});
 assert.equal(missingModelFields(file)[0].alias,"systemId");
 assert.match(requiredMessage(raw,"architecture-model.json#/services/0")! ,/system/);
 assert.match(requiredMessage(raw,"architecture-model.json#/services/1")! ,/name/);
 assert.equal(requiredMessage(raw,"architecture-model.json#/services/2"),undefined);
 assert.equal(requiredMessage("bad","architecture-model.json#/services/1"),undefined);
});

import {changePolicy,configurationOpen} from "../src/bpmn/story-context.ts";
test("MCP replaces extra inference and can be enabled on a rejected API draft",()=>{
 const config=changePolicy({contextMode:"COMPACT",strategy:"GRAPH",expand:"true"},"mcpReads","8");
 assert.equal(config.mcpReads,"8");
 assert.equal(config.expand,undefined);
 assert.equal(changePolicy(config,"mcpReads","").mcpReads,undefined);
 const step={kind:"AGENT",state:"UNKNOWN",attempts:1,failureCode:"model-gateway-http-502-codex-answer-too-long"} as Work;
 assert.equal(configurationOpen("ENABLED",[step]),true);
 assert.equal(configurationOpen("ENABLED",[{...step,state:"CLAIMED"}]),false);
});

test("object workspace selects MCP for live migration and preserves budgets",()=>{
 const settings=changePolicy({contextMode:"COMPACT",strategy:"GRAPH",expand:"true",stageBudget:"15000",fullStages:"api"},"strategy","OBJECT");
 assert.equal(settings.mcpReads,"16");
 assert.equal(settings.stageBudget,"15000");
 assert.equal(settings.expand,undefined);
 assert.equal(settings.fullStages,undefined);
 assert.equal(changePolicy(settings,"mcpReads","8").mcpReads,"8");
 assert.equal(changePolicy(settings,"contextMode","FULL").strategy,undefined);
});
