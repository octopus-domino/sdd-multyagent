import {test} from "node:test";
import assert from "node:assert/strict";
import {inspectBrowserSuite} from "../src/bpmn/browser-suite.ts";

const sample=(id:string)=>({id,steps:[["click","#submit"],["visible","#result"]]});
test("legacy grouped browser suite has an explicit group count and no invented failures",()=>{
 const cases=["AAA","BBB","CCC","DDD"].map(sample);
 const result=inspectBrowserSuite(JSON.stringify({cases:[...cases,[sample("EEE"),sample("FFF")],[sample("GGG")],[sample("HHH"),sample("III")]]}));
 assert.equal(result.count,9);
 assert.equal(result.issues.length,0);
 assert.equal(result.groups.length,3);
 assert.match(result.groups[0],/cases\[4\]/);
});
test("locates invalid commands, argument count, duplicate IDs and missing assertions",()=>{
 const {issues}=inspectBrowserSuite(JSON.stringify({cases:[sample("SUM"),{id:"SUM",steps:[["click","#a","extra"],["wait","#x"]]}]}));
 assert.equal(issues.length,4);
 assert.ok(issues.every(i=>i.includes("SUM · cases[1]")));
 assert.ok(issues.some(i=>i.includes("Шаг 1")&&i.includes("click")));
 assert.ok(issues.some(i=>i.includes("Шаг 2")&&i.includes("wait")));
 assert.ok(inspectBrowserSuite("{").issues.length);
});
