import {test} from "node:test";
import assert from "node:assert/strict";
import {planOwners,reviewEditIssue} from "../src/bpmn/artifact-document.ts";
import {readFileSync} from "node:fs";

test("plan editor supports several items for the same gate and skips unrelated gates",()=>{
 const doc={schemaVersion:"1.0",stepId:"implementation-plan",title:"План",summary:"Итог",files:{},apiChange:"NONE",
  nodes:["UI","SERVER"].map(id=>({id:"TASK_"+id,kind:"TASK",title:id,statement:"Проверить "+id,links:["REQ_A"],role:"developer",artifactType:"code"}))};
 assert.equal(reviewEditIssue(doc,JSON.stringify(doc)),"");
 doc.nodes[0].role="qa";
 assert.match(reviewEditIssue(doc,JSON.stringify(doc)),/роль/);
});
test("editor assignments agree with the built-in work owners",()=>{
 const skills=JSON.parse(readFileSync(new URL("../../orchestrator/src/main/resources/practice/skills.json",import.meta.url),"utf8"));
 for(const [type,owner] of Object.entries(planOwners))assert.equal(skills[type].role,owner);
 assert.equal(planOwners.requirements,undefined);
 assert.equal(planOwners["implementation-plan"],undefined);
});
