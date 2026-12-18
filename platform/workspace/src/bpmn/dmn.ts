import {empty,fields,issue,policies,phases,risks,changes,type Rule} from "./decisions.ts";
import type {Route,RouteStep} from "./runtime-api.ts";
const ns="https://www.omg.org/spec/DMN/20191111/MODEL/";
const safe=(v:string)=>{if(!/^(?:[A-Za-z][A-Za-z0-9_-]{0,80}|\*)$/.test(v))throw Error("Некорректное значение DMN");return v;};
const inputs=fields.slice(0,4),outputs=fields.slice(4);
export function exportDMN(rules:Rule[],policy="FIRST"){
 if(!policies.includes(policy))throw Error("Неизвестная политика");
 const rows=policy==="FIRST"?[...rules,empty("*","default")]:rules;
 const priority:Record<string,string[]>={generation:["EXPERT","AUTO"],review:["EXPERT","architect","qa","lead","developer","AUTO"],reuse:["FRESH","SAFE"],check:["TRACE_GATE","FAILURE_GATE","AUDIT","TRACE","FAILURE","COMPATIBILITY","BASE"]};
 return '<?xml version="1.0" encoding="UTF-8"?>\n<definitions xmlns="'+ns+'" id="SDD_Profile_1" name="Engineering" namespace="urn:sdd:decisions:1">\n'+
 inputs.map(k=>'<inputData id="source_'+k+'" name="'+k+'"><variable name="'+k+'" typeRef="string"/></inputData>').join("\n")+
 '\n<decision id="engineering" name="engineering">\n'+inputs.map(k=>'<informationRequirement><requiredInput href="#source_'+k+'"/></informationRequirement>').join("\n")+
 '\n<decisionTable hitPolicy="'+policy+'">\n'+inputs.map(k=>'<input label="'+k+'"><inputExpression typeRef="string"><text>'+k+'</text></inputExpression></input>').join("\n")+
 '\n'+outputs.map(k=>'<output name="'+k+'" typeRef="string"'+(policy==="PRIORITY"&&priority[k]?'><outputValues><text>'+priority[k].map(v=>'"'+v+'"').join(", ")+'</text></outputValues></output>':'/>')).join("\n")+
 '\n'+rows.map(r=>'<rule id="rule_'+safe(r.id)+'">'+fields.map((k,i)=>{
  const t=i<4?"inputEntry":"outputEntry";
  return "<"+t+"><text>"+(r[k]==="*"?"-":r[k].split(",").map(v=>'"'+safe(v)+'"').join(", "))+"</text></"+t+">";
 }).join("")+"</rule>").join("\n")+"\n</decisionTable></decision></definitions>";
}
function xml(raw:string){
 if(raw.length>1500000||/<!DOCTYPE|<!ENTITY/i.test(raw))throw Error("Недопустимый XML");
 const doc=new DOMParser().parseFromString(raw,"application/xml");
 if(doc.querySelector("parsererror"))throw Error("Ошибка XML");
 return doc;
}
// Strict structural roundtrip prevents importing ignored scripts, extra rules or unsupported FEEL.
export function importDMN(raw:string,stages:string[]){return importTable(raw,stages).rows;}
export function importTable(raw:string,stages:string[]){
 const doc=xml(raw);
 const policy=doc.getElementsByTagNameNS(ns,"decisionTable")[0]?.getAttribute("hitPolicy")??"";
 const rows=Array.from(doc.getElementsByTagNameNS(ns,"rule")).map(row=>{
  const r=empty("*",row.id.slice(5));
  fields.forEach((k,i)=>{
   const v=row.children[i]?.textContent?.trim()??"";
   r[k]=v==="-"?"*":v.split(", ").map(t=>t.slice(1,-1)).join(",");
  });return r;
 });
 if(policy==="FIRST")rows.pop();
 const error=issue(rows,stages,policy);
 if(error)throw Error(error);
 function canonical(node:Element,depth=0):string{
  if(depth>10||node.namespaceURI!==ns)throw Error("Неизвестный профиль DMN");
  const attrs=Array.from(node.attributes).filter(a=>!a.name.startsWith("xmlns")).map(a=>[a.name,a.value]).sort();
  const text=Array.from(node.childNodes).filter(n=>n.nodeType!==1).map(n=>n.textContent?.trim()).join("");
  return JSON.stringify([node.localName,attrs,text,Array.from(node.children,e=>canonical(e,depth+1))]);
 }
 if(canonical(doc.documentElement)!==canonical(xml(exportDMN(rows,policy)).documentElement))throw Error("Проверьте структуру таблицы и строковые условия профиля SDD.");
 return {rows,policy};
}
const ext="urn:sdd:bpmn:authoring:1";
export type Source={key:string;xml:string};
export function expand(sources:Source[],root:string){
 const route:Route={steps:[],edges:[]},members=new Map<string,string[]>(),active=new Set<string>();
 let invocation=0;
 function visit(key:string,prefix:string){
  const item=sources.find(s=>s.key===key);
  if(!item||active.has(key)||active.size>=12||invocation>256)throw Error("Проверьте ссылку на подпроцесс "+key);
  active.add(key);members.set(key,[...members.get(key)??[],prefix]);
  const proc=xml(item.xml).getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/MODEL","process")[0];
  if(!proc)throw Error("Нет определения процесса");
  const children=Array.from(proc.children);
  const calls=new Map<string,{start:string;success:string}>();
  let start="",success="";
  for(const el of children){
   if(el.localName==="callActivity"){calls.set(el.id,visit(el.getAttribute("calledElement")??"","p"+(++invocation)+"_"));continue;}
   if(!/(?:Task|Event|Gateway)$/.test(el.localName)&&el.localName!=="task")continue;
   const id=prefix+el.id;
   const get=(k:string)=>el.getAttributeNS(ext,k)??"";
   const settings=JSON.parse(get("settings")||"{}");
   if(el.localName==="startEvent")start=id;
   if(el.localName==="endEvent"&&get("endOutcome")!=="STOPPED")success=id;
   const step:RouteStep & {method?:string}={id,instruction:get("instruction")||undefined,method:settings.bmadMethod,kind:get("executorKind")||(!prefix&&id===start?"START":!prefix&&el.localName==="endEvent"?"END":"TRANSIT"),
    artifactType:settings.artifactType??"",role:get("roleKey"),operation:get("operationKey"),name:el.getAttribute("name")||el.id,assignee:"",collectivePolicy:settings.collectivePolicy};
   route.steps.push(step);
   if(route.steps.length>8000)throw Error("Слишком большой маршрут");
  }
  for(const e of children.filter(c=>c.localName==="sequenceFlow")){
   const from=e.getAttribute("sourceRef")??"",to=e.getAttribute("targetRef")??"";
   const test=JSON.parse(e.getAttributeNS(ext,"condition")||"{}");
   route.edges.push({from:calls.get(from)?.success??prefix+from,to:calls.get(to)?.start??prefix+to,
    condition:test.operator&&test.operator!=="eq"?"UNSUPPORTED":String(test.value??"")});
  }
  active.delete(key);
  if(!start||!success)throw Error("Нужны начало и успешное завершение процесса");
  return {start,success};
 }
 visit(root,"");
 return {route,members};
}

// Compile a complete finite truth table into disjoint rectangles, then prove equivalence.
export function importCompiled(raw:string,stages:string[]){
 const bad=()=>new Error("Проверьте полноту и формат матрицы SDD-DMN/1.");
 if(raw.length>1500000||stages.length!==16||new Set(stages).size!==16)throw bad();
 const data=JSON.parse(raw);
 if(data?.schema!=="SDD-DMN/1"||typeof data.sha256!=="string"||!/^[a-f0-9]{64}$/.test(data.sha256)||
  !Array.isArray(data.cases)||data.cases.length!==1008)throw bad();
 const domain={stage:stages,risk:risks,change:changes,phase:phases};
 const dimensions=["stage","phase","risk","change"] as const;
 const output=(row:Rule)=>JSON.stringify([row.generation,row.review,row.reuse,row.check,row.method]);
 const original=new Map<string,Rule>();
 for(const row of data.cases as Rule[]){
  if(!row||Object.keys(row).length!==fields.length||fields.some(k=>!Object.hasOwn(row,k)||typeof row[k]!=="string"||row[k].length>48)||
   dimensions.some(d=>!domain[d].includes(row[d])))throw bad();
  const key=dimensions.map(d=>row[d]).join("/");
  if(original.has(key))throw bad();
  original.set(key,row);
 }
 let rows=[...original.entries()].sort(([a],[b])=>a.localeCompare(b,"en")).map(([,row])=>row);
 for(const d of ["change","risk","stage","phase"] as const){
  const groups=new Map<string,Rule[]>();
  for(const row of rows){
   const key=JSON.stringify(fields.filter(f=>f!==d).map(f=>row[f]));
   const group=groups.get(key)??[];group.push(row);groups.set(key,group);
  }
  rows=[...groups.values()].flatMap(group=>{
   const values=domain[d].filter(x=>group.some(r=>r[d]===x));
   if(values.length===domain[d].length)return [{...group[0],[d]:"*"}];
   return d==="risk"||d==="change"?[{...group[0],[d]:values.join(",")}]:group;
  });
 }
 rows=rows.map((r,i)=>({...r,id:"K"+data.sha256.slice(0,12)+"_"+(i+1)}));
 const problem=issue(rows,stages,"UNIQUE");
 if(problem)throw Error(problem);
 for(const r of original.values()){
  const hits=rows.filter(v=>dimensions.every(k=>v[k]==="*"||v[k].split(",").includes(r[k])));
  if(hits.length!==1||output(hits[0])!==output(r))throw bad();
 }
 return {rows,policy:"UNIQUE",sha256:data.sha256 as string};
}
