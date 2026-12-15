import test from "node:test";
import assert from "node:assert/strict";
import {repairDescriptions,bindModel,flows,modelFile,modelIssue,readModel} from "../src/bpmn/architecture-model.ts";
import {documentDiff,parseArtifact} from "../src/bpmn/artifact-document.ts";
const model={schemaVersion:"1.0",views:["conceptual","system_interfaces","application"],
 systems:[{id:"CLI",name:"Клиент"},{id:"APP",name:"Приложение"}],services:[{id:"SVC",system:"APP",name:"Сервис"}],
 interfaces:[{id:"API",from:"CLI",to:"SVC",name:"Запрос",operationId:"read"}],
 relationships:[{from:"APP",to:"SVC",description:"Вызов"},{from:"SVC",to:"CLI",description:"Ответ"}]};
const raw=JSON.stringify(model);
test("three projections keep the source address and direction",()=>{
 const m=readModel(raw)!;
 assert.equal(modelIssue(m),"");
 assert.deepEqual(flows(m,"conceptual"),[{section:"relationships",from:"APP",to:"CLI",label:"Ответ",index:1}]);
 assert.equal(flows(m,"system_interfaces")[0].to,"SVC");
 assert.equal(flows(m,"application").length,2);
 assert.equal(JSON.stringify(m),raw);
});
test("reject malformed model, dangling endpoints, self loops and duplicate IDs",()=>{
 assert.equal(readModel("bad"),null);
 assert.equal(readModel('{"schemaVersion":"1.0"}'),null);
 for(const id of ["CLI","UNKNOWN"])assert.ok(modelIssue({...model,interfaces:[{...model.interfaces[0],to:id}]}));
 assert.ok(modelIssue({...model,services:[{...model.services[0],id:"APP"}]}));
});
test("old revision repair is explicit and preserves the exact file and other bindings",()=>{
 const doc=parseArtifact(JSON.stringify({stepId:"architecture-model",schemaVersion:"1.0",apiChange:"NONE",title:"A",summary:"B",
 nodes:["AAA","BBB"].map((id,i)=>({kind:"ARCH_MODEL",id,title:id,statement:"X",links:[],file:i?"other.json":undefined})),files:{[modelFile]:raw}}))!;
 const next=bindModel(doc);
 assert.deepEqual(documentDiff(doc,next).map(c=>c.target),["AAA"]);
 assert.equal(next.nodes[0].file,modelFile);
 assert.equal(next.files,doc.files);
 assert.equal(bindModel(next),next);
 const ambiguous={...doc,files:{...doc.files,"other.json":"{}"}};
 assert.equal(bindModel(ambiguous),ambiguous);
});
test("recover a stopped review with missing binding and multiple oversized links atomically",()=>{
 const prefix="😀".repeat(499)+".";
 const make=(tail:string)=>parseArtifact(JSON.stringify({stepId:"architecture-model",schemaVersion:"1.0",apiChange:"NONE",title:"A",summary:"B",
 nodes:[{kind:"ARCH_MODEL",id:"MOD",title:"M",statement:"Состав",links:[]}],files:{[modelFile]:JSON.stringify({...model,
 relationships:model.relationships.map(r=>({...r,description:prefix+tail}))})}}))!;
 const before=make(" Ошибка 413.");
 const after=repairDescriptions(before)!;
 assert.equal(after.nodes[0].file,modelFile);
 assert.equal(after.nodes[0].statement,"Состав\nСвязь 1 (APP → SVC): Ошибка 413.\nСвязь 2 (SVC → CLI): Ошибка 413.");
 assert.equal(modelIssue(readModel(after.files[modelFile])!),"");
 assert.equal(before.nodes[0].file,undefined);
 assert.equal(repairDescriptions(after),null);
 assert.equal(repairDescriptions(make("слово")),null);
 const tail=" Текст".repeat(200);
 assert.equal(repairDescriptions(make(tail))!.nodes[0].statement,`Состав\nСвязь 1 (APP → SVC):${tail}\nСвязь 2 (SVC → CLI):${tail}`);
 assert.equal(repairDescriptions(make(" Текст".repeat(8100))),null);
});
