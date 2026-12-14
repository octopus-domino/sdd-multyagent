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
