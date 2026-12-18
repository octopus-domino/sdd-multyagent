import {test} from "node:test";
import assert from "node:assert/strict";
import {projectGraph,affected,glossary,reviewTargets} from "../src/bpmn/project-graph.ts";
import type {ArtifactRevisionView,Work} from "../src/bpmn/runtime-api.ts";

function fixture(){
 const work:Work[]=[],artifacts:ArtifactRevisionView[]=[];
 const add=(type:string,version:number,nodeId:string,links:string[],pins:Record<string,string>,statement="Описание")=>{
  const id=type+version;
  const raw=JSON.stringify({schemaVersion:"1.0",stepId:type,title:type,summary:"Scope",files:{},apiChange:"NONE",
   nodes:[{kind:"TASK",title:"Название "+nodeId,id:nodeId,links,statement}]});
  work.push({taskId:id,state:"COMPLETE",result:{artifact:raw}} as Work);
  artifacts.push({revision:{id,type,version,sourceTaskId:id,sha256:id,author:"test",createdAt:""},status:"DRAFT",
   controls:[{kind:"artifact.validate",actor:"service",sequence:0,evidence:{},dependencies:Object.fromEntries(Object.entries(pins).map(([k,v])=>[k,{revisionId:v,sha256:v}]))}]});
 };
 return {work,artifacts,add};
}
test("31 revisions, stable pins, independent of ordering and no mutation",()=>{
 const data=fixture();
 for(let i=1;i<=15;i++)data.add("requirements",i,"REQ",[],{});
 for(let i=1;i<=8;i++)data.add("implementation-plan",i,"TASK",["REQ"],{requirements:i===8?"requirements15":"requirements1"});
 for(let i=1;i<=7;i++)data.add("architecture",i,"ADR",["TASK"],{"implementation-plan":"implementation-plan8"});
 data.add("architecture-model",1,"MODEL",["ADR"],{architecture:"architecture7"});
 data.artifacts.reverse();
 const before=JSON.stringify(data),g=projectGraph(data);
 assert.equal(g.snapshots.size,31);assert.equal(g.current.length,4);
 assert.equal(g.resolve("REQ","implementation-plan2")?.view.revision.version,1);
 assert.equal(g.resolve("REQ","implementation-plan8")?.view.revision.version,15);
 assert.deepEqual(g.walk(["architecture-model1/MODEL"],false).map(r=>r.item.node.id),["MODEL","ADR","TASK","REQ"]);
 assert.deepEqual(affected(g,"requirements15",["REQ"]).map(r=>r.distance),[0,1,2,3]);
 assert.equal(JSON.stringify(data),before);
});
test("no false links across conflicting hashes, ambiguous IDs and absent material",()=>{
 const data=fixture();
 data.add("requirements",1,"REQ",[],{});
 data.add("api",1,"REQ",[],{});
 data.add("code",1,"CODE",["REQ"],{requirements:"requirements1"});
 data.artifacts[2].controls[0].dependencies.requirements.sha256="wrong";
 const g=projectGraph(data);
 assert.equal(g.resolve("REQ"),undefined);
 assert.equal(g.resolve("REQ","code1"),undefined);
 assert.deepEqual(g.broken.get("code1/CODE"),["REQ"]);
 data.work.pop();
 assert.equal(projectGraph(data).snapshots.get("code1")?.doc,null);
});
test("cycle traversal stops and glossary distinguishes competing definitions",()=>{
 const data=fixture();
 data.add("requirements",1,"ONE",["TWO"],{},"Платформа обработки (ПО).");
 data.add("api",1,"TWO",["ONE"],{},"Программное обеспечение (ПО). API");
 const g=projectGraph(data);
 assert.equal(g.walk(["api1/TWO"],true).length,2);
 assert.equal(glossary(g).get("ПО")?.definitions.size,2);
 assert.equal(glossary(g).get("API")?.items.size,1);
});
test("role-specific changed plan only",()=>{
 const plan={roles:[{role:"qa",state:"CHANGED",pendingParts:["AC_A"],retainedParts:["REQ_B"]}]};
 assert.deepEqual(reviewTargets(plan,"qa"),{pending:["AC_A"],retained:["REQ_B"]});
 assert.equal(reviewTargets(plan,"developer"),undefined);
 assert.equal(reviewTargets({roles:[{role:"qa",state:"REQUIRED"}]},"qa"),undefined);
});
import {taskNames,namedText} from "../src/bpmn/project-graph.ts";
import type {Detail} from "../src/bpmn/runtime-api.ts";
test("legacy UUIDs resolve to the exact source task, revision or decision without changing source text",()=>{
 const source="ddda8564-f5fe-11f1-b962-540a40baa012",decision="58e76abe-f600-11f1-b962-540a40baa012";
 const rev="11111111-2222-3333-4444-555555555555",unknown="00000000-2222-3333-4444-555555555555";
 const artifact=JSON.stringify({schemaVersion:"1.0",stepId:"requirements",title:"Веб-калькулятор",summary:"ТЗ",files:{},apiChange:"NONE",nodes:[]});
 const d={work:[{taskId:source,state:"COMPLETE",result:{artifact}},{taskId:decision,state:"COMPLETE",operation:"human.review",result:{}}],
 artifacts:[{revision:{id:rev,type:"requirements",version:15,sourceTaskId:source},controls:[]}],
 passport:{replies:[{taskId:decision,type:"requirements",role:"analyst",answer:"Принято"}]}} as unknown as Detail;
 const before=JSON.stringify(d);
 const names=taskNames(d,projectGraph(d),{requirements:"ТЗ"},{analyst:"Аналитик"},k=>k);
 assert.equal(namedText(source+" и "+rev.toUpperCase()+" · "+decision+" "+unknown,names),
  "Веб-калькулятор · ред. 15 и Веб-калькулятор · ред. 15 · Решение · Аналитик · ТЗ "+unknown);
 assert.equal(JSON.stringify(d),before);
});

import {objectHistory} from "../src/bpmn/object-history.ts";
test("field timeline resolves pins and deletion without crossing unreadable versions or stages",()=>{
 const data=fixture();
 const body=(action:string)=>"MODEL/1 "+JSON.stringify({action,result:"ok",dependency:"api",check:"test"});
 data.add("requirements",1,"REQ",[],{});
 data.add("requirements",2,"REQ",[],{});
 data.add("implementation-plan",1,"X",["REQ"],{requirements:"requirements1"},body("A"));
 data.add("implementation-plan",2,"X",["REQ"],{requirements:"requirements2"},body("B"));
 data.add("implementation-plan",3,"X",["REQ"],{requirements:"requirements2"},body("B"));
 data.add("implementation-plan",4,"Y",[],{});
 data.add("implementation-plan",5,"X",[],{},body("C"));
 data.add("implementation-plan",6,"X",[],{},body("D"));
 data.work.at(-1)!.result.artifact="bad";
 data.add("implementation-plan",7,"X",[],{},body("E"));
 data.add("architecture",1,"X",[],{});
 const graph=projectGraph({...data,artifacts:data.artifacts.reverse()});
 const events=objectHistory(graph,graph.latest.get("implementation-plan")!.items[0]);
 assert.deepEqual(events.map(x=>x.label),["Нет данных для сравнения","Редакция недоступна","Объект снова появился","Удалён","Изменён","Создан"]);
 assert.deepEqual(events[4].changes.map(c=>c.label),["Действие","Источник связи"]);
 assert.equal(events[4].changes[0].before,"A");
 assert.equal(events[4].changes[0].after,"B");
});
