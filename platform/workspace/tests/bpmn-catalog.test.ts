import test from "node:test";
import assert from "node:assert/strict";
import {catalog,defaultOperation,taskIssues,supportedRoles,readCondition,readMappings,operationForKind} from "../src/bpmn/catalog.ts";
import {checkXmlText,defaults,filename} from "../src/bpmn/editor-utils.ts";
test("catalog version keys are unique and future operations are not admitted",()=>{
 assert.equal(new Set(catalog.map(x=>x.key)).size,catalog.length);
 for(const provider of ["Kaneo","GitHub","Jenkins","Solar"])assert.ok(catalog.filter(x=>x.provider===provider).every(x=>x.availability==="PLANNED"));
 assert.equal(defaultOperation("AGENT"),"agent.execute");
 assert.equal(defaultOperation("HUMAN"),"human.work");
 assert.ok(!supportedRoles("AGENT").some(([id])=>id==="product"));
});
test("draft check flags incompatible operation and missing output",()=>{
 assert.equal(taskIssues("AGENT","analyst","agent.execute","[]","ТЗ").length,0);
 assert.ok(taskIssues("HUMAN","analyst","agent.execute","[]","ТЗ").length);
 assert.ok(taskIssues("AGENT","product","agent.execute","[]","").length>=2);
 assert.ok(taskIssues("AGENT","analyst","agent.execute",'[{"port":"a","source":"b"},{"port":"a","source":"c"}]',"ТЗ").length);
});
test("metadata is bounded and conditions are typed",()=>{
 assert.deepEqual(readMappings('[{"port":"task","source":"story"}]'),[{port:"task",source:"story"}]);
 assert.throws(()=>readMappings("null"));
 assert.deepEqual(readCondition('{"field":"decision","operator":"eq","value":"APPROVE"}'),{field:"decision",operator:"eq",value:"APPROVE"});
 assert.throws(()=>readCondition('{"field":"x","operator":"eval","value":"x"}'));
 assert.equal(defaults("AGENT").executorKind,"AGENT");
});
test("unsafe XML and oversized documents rejected before import",()=>{
 assert.throws(()=>checkXmlText("<!DOCTYPE x [<!ENTITY x SYSTEM 'file:///a'>]><x/>"));
 assert.throws(()=>checkXmlText("x".repeat(240001)));
 assert.throws(()=>checkXmlText("  "));
 assert.doesNotThrow(()=>checkXmlText("<bpmn:definitions/>"));
 assert.equal(filename("Новый процесс"),"Новый-процесс.bpmn");
});

test("executor substitution preserves work contract but never substitutes an independent approval",()=>{
 assert.equal(operationForKind("agent.execute","HUMAN"),"human.produce");
 assert.equal(operationForKind("human.produce","AGENT"),"agent.execute");
 assert.equal(operationForKind("agent.rework","HUMAN"),"human.rework");
 assert.equal(operationForKind("human.decide","AGENT"),null);
 assert.equal(operationForKind("human.review","AGENT"),null);
});
