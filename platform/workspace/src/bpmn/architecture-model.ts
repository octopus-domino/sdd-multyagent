import type {ArtifactDocument} from "./artifact-document.ts";

export const modelFile="architecture-model.json";
export type Element={id:string;name:string};
export type Service=Element & {system:string};
export type Link={from:string;to:string};
export type Model={
 systems:Element[];
 services:Service[];
 interfaces:(Element & Link & {operationId?:string})[];
 relationships:(Link & {description:string})[];
};
export type Section=keyof Model;
export type View="conceptual"|"system_interfaces"|"application";

export function readModel(raw:string):Model|null {
 try {
  const x=JSON.parse(raw);
  const object=(r:any)=>r && typeof r==="object"&&!Array.isArray(r);
  const strings=(r:any,...keys:string[])=>object(r)&&keys.every(k=>typeof r[k]==="string");
  if(x.schemaVersion!=="1.0"||![x.systems,x.services,x.interfaces,x.relationships].every(Array.isArray)||
    !x.systems.every((r:any)=>strings(r,"id","name"))||
    !x.services.every((r:any)=>strings(r,"id","name","system"))||
    !x.interfaces.every((r:any)=>strings(r,"id","name","from","to")&&(r.operationId===undefined||typeof r.operationId==="string"))||
    !x.relationships.every((r:any)=>strings(r,"from","to","description")))return null;
  return x;
 }catch{return null;}
}

export function modelIssue(m:Model):string {
 const items=[...m.systems,...m.services,...m.interfaces];
 if(!m.systems.length||!m.services.length||m.systems.length>30||m.services.length>50||m.interfaces.length>50||m.relationships.length>100)
  return "Проверьте количество систем (1–30), сервисов (1–50), интерфейсов (до 50) и связей (до 100).";
 if(new Set(items.map(i=>i.id)).size!==items.length)return "Повторяются идентификаторы элементов модели.";
 for(const i of items)if(!/^[A-Z][A-Z0-9_]{2,63}$/.test(i.id)||!i.name.trim()||[...i.name].length>200)return "Проверьте ID и название элемента "+i.id;
 const ids=new Set(m.systems.map(i=>i.id));
 for(const s of m.services)if(!ids.has(s.system))return "Не найдена система сервиса "+s.id;
 m.services.forEach(s=>ids.add(s.id));
 const ops=m.interfaces.flatMap(i=>i.operationId===undefined?[]:[i.operationId]);
 if(new Set(ops).size!==ops.length||ops.some(id=>!/^[A-Za-z][A-Za-z0-9_]{0,127}$/.test(id)))return "Проверьте формат и уникальность operationId.";
 for(const l of [...m.interfaces,...m.relationships]){
  if(!ids.has(l.from)||!ids.has(l.to)||l.from===l.to)return "Проверьте концы связи "+l.from+" → "+l.to;
  if("description" in l&&(!l.description.trim()||[...l.description].length>500))return "Описание связи "+l.from+" → "+l.to+" должно содержать от 1 до 500 символов.";
 }
 return "";
}

export function bindModel(doc:ArtifactDocument) {
 if(doc.stepId!=="architecture-model"||Object.keys(doc.files).length!==1||!doc.files[modelFile]?.trim())return doc;
 const nodes=doc.nodes.map(n=>n.kind==="ARCH_MODEL"&&(n.file==null||typeof n.file==="string"&&!n.file.trim())?{...n,file:modelFile}:n);
 return nodes.some((n,i)=>n!==doc.nodes[i])?{...doc,nodes}:doc;
}

// Project cross-system relations without changing the editable source endpoints.
export function flows(model:Model,view:View) {
 const owners=new Map(model.services.map(s=>[s.id,s.system]));
 const endpoint=(id:string)=>view==="conceptual"?owners.get(id)??id:id;
 const section=view==="system_interfaces"?"interfaces":"relationships";
 return model[section].map((link,index)=>({
  section:section as Section,index,from:endpoint(link.from),to:endpoint(link.to),
  label:"name" in link?link.name:link.description
 })).filter(row=>view!=="conceptual"||row.from!==row.to);
}

// Explicit draft-only recovery for older runs. Match ArchitectureDescriptions on the server.
export function repairDescriptions(doc:ArtifactDocument) {
 const next=bindModel(doc);
 const owners=next.nodes.filter(n=>n.kind==="ARCH_MODEL");
 if(doc.stepId!=="architecture-model"||owners.length!==1||owners[0].file!==modelFile||Object.keys(next.files).length!==1)return null;
 const model=readModel(next.files[modelFile]);
 if(!model)return null;
 let statement=owners[0].statement;
 for(const [i,edge] of model.relationships.entries()){
  const text=edge.description;
  if([...text].length<=500)continue;
  const limit=[...text].slice(0,500).join("").length;
  let cut=0;
  for(const match of text.matchAll(/[.!?](?=\s+\p{Lu})/gu)){
   if(match.index>=limit)break;
   cut=match.index+1;
  }
  if(!cut)return null;
  edge.description=text.slice(0,cut);
  statement+="\nСвязь "+(i+1)+" ("+edge.from+" → "+edge.to+"):"+text.slice(cut);
 }
 if(statement===owners[0].statement||[...statement].length>1500||modelIssue(model))return null;
 const raw=JSON.stringify(model);
 const result={...next,nodes:next.nodes.map(n=>n===owners[0]?{...n,statement}:n),files:{[modelFile]:raw}};
 return raw.length<=12000&&JSON.stringify(result).length<=48000?result:null;
}

const requiredFields={systems:["id","name"],services:["id","name","system"],interfaces:["id","name","from","to"],relationships:["from","to","description"]} as const;
export function missingModelFields(raw:string){
 const missing:{section:Section;index:number;field:string;options:string[];alias?:string}[]=[];
 try{
  const data=JSON.parse(raw);
  const systems:string[]=Array.isArray(data.systems)?data.systems.map((s:any)=>s?.id).filter((id:any)=>typeof id==="string"):[];
  for(const section of Object.keys(requiredFields) as Section[]){
   if(!Array.isArray(data[section]))continue;
   data[section].forEach((row:any,index:number)=>{
    if(!row||typeof row!=="object"||Array.isArray(row))return;
    for(const field of requiredFields[section])if(!Object.hasOwn(row,field)){
     const alias=field==="system"&&Object.hasOwn(row,"systemId")&&systems.includes(row.systemId)?"systemId":undefined;
     missing.push({section,index,field,options:field==="system"?systems:[],alias});
    }
   });
  }
 }catch{return [];}
 return missing;
}
export function requiredMessage(raw?:string,location?:string){
 const match=location?.match(/^architecture-model\.json#\/(systems|services|interfaces|relationships)\/(\d+)$/);
 if(!raw||!match)return;
 try{
  const fields=missingModelFields(JSON.parse(raw).files[modelFile]).filter(m=>m.section===match[1]&&m.index===Number(match[2]));
  if(fields.length)return "Заполните обязательные поля "+fields.map(m=>m.field).join(", ")+". "+
   (fields.some(m=>m.field==="system")?"В system выберите идентификатор системы из systems. ":"")+"Исправить можно в редакторе модели.";
 }catch{return;}
}
