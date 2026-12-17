import {checkXmlText} from "./editor-utils.ts";
import type {Spec} from "./model.ts";

const esc=(x:string)=>x.replace(/[&<>"']/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&apos;"}[c]!));
type Point=[number,number];

/** One decision or one transition, never an inferred sequence of business activities. */
export function ruleDiagram(title:string,rule:Spec){
 const {fields,domains,initial,rows,examples}=rule;
 const machine=initial!==undefined;
 const fail=():never=>{throw Error("Для схемы нужно полное правило с однозначными результатами и проверенными примерами.");};
 if(!fields.length||!rows.length||!examples.length||rows.length>1024||domains.length!==fields.length||
  domains.some(d=>!d.length||new Set(d).size!==d.length)||domains.reduce((n,d)=>n*d.length,1)!==rows.length||
  machine&&(fields.length!==2||!domains[0].includes(initial)))fail();
 const cases=new Map<string,string>(),branches=new Map<string,string[]>();
 for(const row of rows){
  const key=JSON.stringify(row.slice(0,-1)),out=row.at(-1)!;
  if(row.length!==fields.length+1||!out||cases.has(key)||fields.some((_,i)=>!domains[i].includes(row[i]))||machine&&!domains[0].includes(out))fail();
  cases.set(key,out);
  const label=fields.map((f,i)=>f+" = "+JSON.stringify(row[i])).join(" ∧ ");
  if(!branches.has(out))branches.set(out,[]);
  branches.get(out)!.push(label);
 }
 for(const ex of examples)if(ex.length!==fields.length+1||cases.get(JSON.stringify(ex.slice(0,-1)))!==ex.at(-1))fail();
 const nodes:string[]=[],flows:string[]=[],shapes:string[]=[],edges:string[]=[];
 function shape(id:string,type:string,label:string,x:number,y:number,w:number,h:number,doc=""){
  nodes.push(`<bpmn:${type} id="${id}" name="${esc(label)}">${doc?"<bpmn:documentation>"+esc(doc)+"</bpmn:documentation>":""}</bpmn:${type}>`);
  shapes.push(`<bpmndi:BPMNShape id="${id}_di" bpmnElement="${id}"><dc:Bounds x="${x}" y="${y}" width="${w}" height="${h}"/></bpmndi:BPMNShape>`);
 }
 function edge(from:string,to:string,points:Point[],label="",condition=""){
  const id="Flow_"+flows.length;
  flows.push(`<bpmn:sequenceFlow id="${id}" sourceRef="${from}" targetRef="${to}" name="${esc(label)}">${condition?"<bpmn:documentation>"+esc(condition)+"</bpmn:documentation>":""}</bpmn:sequenceFlow>`);
  edges.push(`<bpmndi:BPMNEdge id="${id}_di" bpmnElement="${id}">${points.map(([x,y])=>`<di:waypoint x="${x}" y="${y}"/>`).join("")}</bpmndi:BPMNEdge>`);
 }
 const mid=100+(branches.size-1)*80;
 shape("Start","startEvent",machine?"Событие":"Вход",30,mid-18,36,36);
 shape("Rule","businessRuleTask",machine?"Определить переход":"Проверить условия",120,mid-45,160,90,JSON.stringify(rule));
 edge("Start","Rule",[[66,mid],[120,mid]]);
 if(branches.size>1){
  shape("Choice","exclusiveGateway","",345,mid-25,50,50);
  edge("Rule","Choice",[[280,mid],[345,mid]]);
 }
 let i=0;
 for(const [result,conditions] of branches){
  const y=100+i*160,id="Result_"+i,end="End_"+i;
  const full=conditions.map(c=>"("+c+")").join(" ∨ ");
  const label=full.length<=72?full:conditions.length+" усл. · см. таблицу";
  shape(id,"task",(machine?"Перейти в ":"Результат · ")+result,630,y-55,210,110,full);
  shape(end,"endEvent","",915,y-18,36,36);
  if(branches.size===1)edge("Rule",id,[[280,y],[630,y]],"Все входы",full);
  else edge("Choice",id,y===mid?[[395,y],[630,y]]:[[370,mid+Math.sign(y-mid)*25],[370,y],[630,y]],label,full);
  edge(id,end,[[840,y],[915,y]]);
  i++;
 }
 const xml=`<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" id="Definitions_Rule" targetNamespace="urn:sdd:product">
<bpmn:process id="Process_Rule" isExecutable="false" name="${esc(title)}">${nodes.join("")}${flows.join("")}</bpmn:process>
<bpmndi:BPMNDiagram id="Diagram_Rule"><bpmndi:BPMNPlane id="Plane_Rule" bpmnElement="Process_Rule">${shapes.join("")}${edges.join("")}</bpmndi:BPMNPlane></bpmndi:BPMNDiagram></bpmn:definitions>`;
 checkXmlText(xml);
 return xml;
}
