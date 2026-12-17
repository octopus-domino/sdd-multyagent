import {test} from "node:test";
import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {schema,decode,encodeFacts,difference,affected,modelRows} from "../src/bpmn/formal.ts";
import {changePolicy} from "../src/bpmn/story-context.ts";
test("model schemas match the server including field order",()=>{
 const file=new URL("../../orchestrator/src/main/resources/practice/model-fields.json",import.meta.url);
 assert.equal(JSON.stringify(schema),JSON.stringify(JSON.parse(readFileSync(file,"utf8"))));
 for(const [kind,fields] of Object.entries(schema)){
  const facts=Object.fromEntries(Object.keys(fields).map(k=>[k,"1 · x"]));
  assert.deepEqual(decode(kind,encodeFacts(kind,facts)),facts);
  assert.deepEqual(decode(kind,"MODEL/1 "+JSON.stringify(facts)),facts);
  assert.equal(decode(kind,"historical text"),undefined);
 }
});
test("exact changes and downstream scope include removed links",()=>{
 const req={kind:"CRITERION",id:"AC1",title:"A",statement:encodeFacts("CRITERION",{given:"1",when:"+1",then:"2"}),links:[]};
 const edit={...req,statement:encodeFacts("CRITERION",{given:"1",when:"+1",then:"3"})};
 assert.deepEqual(difference(req,edit),[{label:"Тогда",from:"2",to:"3"}]);
 const doc={schemaVersion:"1.0",title:"D",stepId:"test-plan",summary:"",apiChange:"NONE",files:{},nodes:[req,{...edit,id:"TEST",links:["AC1"]},{...req,id:"UNRELATED"}]};
 assert.deepEqual(modelRows(doc)[0].incoming,["TEST"]);
 assert.deepEqual(affected(doc,{...doc,nodes:[edit]},["AC1"]),["TEST"]);
 assert.equal(changePolicy({modelPin:"1:abc",strategy:"OBJECT",contextMode:"COMPACT"},"strategy","ROLE").modelPin,undefined);
});
import {apiChanges} from "../src/bpmn/formal.ts";
test("compare exact operations, responses, security and required fields",()=>{
 const a={paths:{"/a":{post:{operationId:"save",security:[{}],responses:{"201":{}}}}},components:{schemas:{A:{required:["id"],properties:{id:{type:"integer"}}}}}};
 assert.deepEqual(apiChanges(JSON.stringify(a),JSON.stringify(a)),[]);
 const b={paths:{"/a":{post:{security:[],responses:{"200":{}}}}},components:{schemas:{A:{required:[],properties:{}}}}};
 const changes=apiChanges(JSON.stringify(a),JSON.stringify(b));
 assert.equal(changes.length,5);
 assert.ok(changes.some(c=>c.area==="A.id"));
});
import {decisionXml} from "../src/bpmn/formal.ts";
test("decision table escapes model text and preserves every tuple",()=>{
 const xml=decisionXml("x < y",["zero & sign"],[["yes","<zero>"],["no","OK"]]);
 assert.equal(xml.match(/<rule id/g)?.length,2);
 assert.ok(xml.includes("hitPolicy=\"UNIQUE\"")&&xml.includes("&lt;zero&gt;")&&xml.includes("&amp;"));
});

import {planRows,planCoverage} from "../src/bpmn/formal.ts";
test("work plan preserves task order, resolves roles and groups references once",()=>{
 const doc={schemaVersion:"1.0",stepId:"implementation-plan",title:"",summary:"",files:{},apiChange:"NONE",nodes:[
  {kind:"TASK",title:"Контракт",id:"TASK_API",role:"architect",artifactType:"api",links:["REQ_ONE","REQ_TWO","REQ_ONE"],statement:encodeFacts("TASK",{action:"Описать",dependency:"Решения",result:"OpenAPI",check:"Примеры"})},
  {kind:"TASK",title:"Проверки",id:"TASK_QA",role:"qa",links:["REQ_ONE"],statement:"Старая редакция"},
  {kind:"TASK",title:"Форма",id:"TASK_WEB",role:"developer",links:[],statement:"UI"}
 ]};
 const rows=(q="")=>planRows(doc,{architect:"Архитектор",developer:"Разработчик"},{api:"Контракт API"},q);
 assert.deepEqual(rows().map(r=>r.owner),["Архитектор","Тестировщик","Разработчик"]);
 assert.equal(rows("архитектор")[0].parts?.result,"OpenAPI");
 assert.equal(rows("Проверки")[0].parts,undefined);
 assert.equal(rows("req_one").length,2);
 assert.deepEqual(planCoverage(rows()).map(([id,tasks])=>[id,tasks.length]),[["REQ_ONE",2],["REQ_TWO",1]]);
 assert.equal(doc.nodes[0].links.length,3);
});
