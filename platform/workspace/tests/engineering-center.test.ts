import {test} from "node:test";
import assert from "node:assert/strict";
import {areas,methodsFor,attachSkill} from "../src/bpmn/engineering-center.ts";
import {empty,issue} from "../src/bpmn/decisions.ts";
import {recipes} from "../src/bpmn/delivery.ts";

test("the five destinations use the existing method and recipe catalogues",()=>{
 assert.deepEqual(areas.map(([name])=>name),["BPMN","DMN","BMAD","Симулятор","Мониторинг"]);
 const list=methodsFor([],[]);
 assert.equal(list.length,16);
 assert.equal(list.filter(m=>m.recipe).length,recipes.length);
 for(const {stage,method,recipe} of list){
  if(recipe)assert.equal(recipe.role,method.role);
  const rule={...empty(stage,"R1"),phase:"CREATE",method:method.key};
  assert.ok(!issue([rule],list.map(m=>m.stage),"FIRST"));
  const mapped=methodsFor([rule],[]).filter(m=>m.bindings.length);
  assert.deepEqual(mapped.map(m=>m.stage),[stage]);
 }
});
test("BMAD additions are disabled, scoped by stage, and never mutate the original version",()=>{
 const existing={...recipes[0],enabled:true};
 const imported={...recipes[1],enabled:true};
 const original=[existing];
 const updated=attachSkill(original,imported);
 assert.equal(original.length,1);
 assert.equal(existing.enabled,true);
 assert.equal(imported.enabled,true);
 assert.equal(updated[1].enabled,false);
 assert.equal(methodsFor([],updated).find(m=>m.stage===imported.stage)?.skill?.enabled,false);
 assert.throws(()=>attachSkill(updated,imported));
 assert.throws(()=>attachSkill(Array(64).fill(existing),imported));
 assert.equal(methodsFor([],[{...existing,role:"other"}]).filter(m=>m.skill).length,0);
});
