import {test} from "node:test";
import assert from "node:assert/strict";
import {pack,unpack,proposal,seed,diagramMode} from "../src/bpmn/diagrams.ts";
import {documentText} from "../src/bpmn/model.ts";
import type {Frame,Vertex} from "../src/bpmn/product-network.ts";
const base:Vertex={kind:"COMPONENT",key:"note:c",source:"Model",id:"c",version:1,sha:"v1",title:'Calc & <sum> "X"',body:"",file:"",share:false,links:[]};
const f:Frame={head:"head",project:"p",version:2,stale:{},pending:[],history:[],nodes:[base]};
test("C4 escapes titles, traces source links and excludes stale nodes",()=>{
 const other={...base,key:"note:b",links:[{type:"uses",target:base.key}]};
 const result=seed("C4",{...f,nodes:[base,other]});
 assert.match(result.xml,/Calc &amp; &lt;sum&gt; &quot;X&quot;/);
 assert.match(result.xml,/source="g1" target="g0"/);
 assert.deepEqual(seed("C4",{...f,stale:{[base.key]:["git"]}}).keys,[]);
});
test("ER uses confirmed field definitions, groups by entity and never infers foreign keys",()=>{
 const field=(id:string)=>({...base,kind:"DATA",key:"note:"+id,body:"MODEL/1 "+JSON.stringify({
  entity:"Account",field:id,type:"integer",key:String(id==="id"),required:"true"})});
 const diagram=seed("ER",{...f,nodes:[field("id"),field("balance")]});
 assert.equal(diagram.xml.match(/value="Account"/g)?.length,1);
 assert.match(diagram.xml,/PK  id/);
 assert.equal(diagram.keys.length,2);
 assert.doesNotMatch(diagram.xml,/edge="1"/);
});
test("review round trip preserves UTF-8, edit ID and version without sharing payload",async()=>{
 const raw="<mxfile>Калькулятор</mxfile>";
 const body=await pack("C4",raw);
 assert.equal(await unpack(body),raw);
 assert.equal(diagramMode(body),"C4");
 const patch=proposal(f,"C4","Карта",body,[base.key,base.key]);
 assert.equal(patch.base,f.head);
 assert.equal(patch.notes[0].share,false);
 assert.equal(patch.notes[0].links.length,1);
 const old={...base,...patch.notes[0],source:"Markdown",kind:"NOTE",key:"note:"+patch.notes[0].id};
 const current={...f,nodes:[base,old]};
 assert.equal(proposal(current,"C4","Новая карта",body,[],old).notes[0].id,old.id);
 assert.throws(()=>proposal(f,"C4","Карта",body,[],old));
 assert.throws(()=>proposal(f,"ER","Карта",body,[]));
 assert.doesNotMatch(documentText(current,true),/SDD-DIAGRAM/);
 await assert.rejects(pack("BPMN","<!DOCTYPE definitions>"));
 await assert.rejects(pack("ER","x".repeat(240001)));
});

import {ruleDiagram} from "../src/bpmn/rule-diagram.ts";
import {BpmnModdle} from "bpmn-moddle";
test("decision diagram roundtrips in BPMN 2 with geometry, escaped data and one outcome per group",async()=>{
 const spec={fields:["x"],domains:[["0","1","2"]],rows:[["0","<err>"],["1","ok"],["2","ok"]],examples:[["1","ok"]]};
 const xml=ruleDiagram("A & B",spec);
 const {rootElement,warnings}=await new BpmnModdle().fromXML(xml);
 assert.deepEqual(warnings,[]);
 const process=rootElement.rootElements[0];
 assert.equal(process.isExecutable,false);
 assert.equal(process.name,"A & B");
 assert.equal(process.flowElements.filter((e:any)=>e.$type==="bpmn:task"||e.$type==="bpmn:Task").length,2);
 assert.equal(rootElement.diagrams[0].plane.planeElement.length,process.flowElements.length);
 assert.deepEqual(JSON.parse(process.flowElements.find((e:any)=>e.id==="Rule").documentation[0].text),spec);
 assert.throws(()=>ruleDiagram("bad",{...spec,rows:spec.rows.slice(1)}));
 assert.throws(()=>ruleDiagram("bad",{...spec,examples:[["1","fail"]]}));
});
test("machine is projected as one step with valid target states",()=>{
 const spec={fields:["state","event"],domains:[["A","B"],["go"]],initial:"A",rows:[["A","go","B"],["B","go","B"]],examples:[["A","go","B"]]};
 assert.match(ruleDiagram("Switch",spec),/Перейти в B/);
 assert.throws(()=>ruleDiagram("Switch",{...spec,rows:[["A","go","B"],["B","go","C"]]}));
});

test("a single review binds new objects and the private diagram to the same project head",async()=>{
 const body=await pack("BPMN","<definitions/>");
 const change={id:"p1",title:"Расчёт",kind:"PROCESS",body:"{}",file:"",links:[],share:true};
 const patch=proposal(f,"BPMN","Расчёт",body,["note:p1"],undefined,[change],"canvas");
 assert.deepEqual(patch.notes.map(n=>n.id),["canvas","p1"]);
 assert.equal(patch.notes[0].share,false);
 assert.equal(patch.notes[1].share,true);
 assert.equal(patch.project,f.project);
 assert.throws(()=>proposal(f,"BPMN","Расчёт",body,["note:missing"],undefined,[change],"canvas"));
 assert.throws(()=>proposal(f,"BPMN","Расчёт",body,[],undefined,[change],"p1"));
});
test("ER arrows connect individual field IDs even in the same entity",()=>{
 const field=(id:string)=>({...base,kind:"DATA",key:"note:"+id,body:"MODEL/1 "+JSON.stringify({
  entity:"Account",field:id,type:"integer",key:"false",required:"true"})});
 const diagram=seed("ER",{...f,nodes:[field("id"),{...field("parent"),links:[{type:"uses",target:"note:id"}]}]});
 assert.match(diagram.xml,/source="g0r1" target="g0r0"/);
 assert.match(diagram.xml,/sddLinks=".*note:id/);
});
