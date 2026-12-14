import {parseArtifact,type ArtifactDocument,type ArtifactNode} from "./artifact-document.ts";
import type {ArtifactRevisionView,Detail} from "./runtime-api.ts";

export type Vertex={key:string;node:ArtifactNode;view:ArtifactRevisionView};
export type Snapshot={view:ArtifactRevisionView;doc:ArtifactDocument|null;items:Vertex[];pins:Map<string,string>};
export type Graph=ReturnType<typeof projectGraph>;
export const keyFor=(revision:string,id:string)=>revision+"/"+id;

// The journal is authoritative. Never join by version number, title or model-generated text.
export function projectGraph(detail:Pick<Detail,"artifacts"|"work">){
 const material=new Map(detail.work.filter(w=>w.state==="COMPLETE").map(w=>[w.taskId,w.result.artifact]));
 const snapshots=new Map<string,Snapshot>(),latest=new Map<string,Snapshot>();
 const vertices=new Map<string,Vertex>(),byId=new Map<string,Vertex[]>();
 const outgoing=new Map<string,Vertex[]>(),incoming=new Map<string,Vertex[]>(),broken=new Map<string,string[]>();
 for(const view of detail.artifacts??[]){
  const r=view.revision,raw=material.get(r.sourceTaskId);
  const parsed=typeof raw==="string"?parseArtifact(raw):null;
  const doc=parsed?.stepId===r.type?parsed:null;
  const items=(doc?.nodes??[]).map(node=>({key:keyFor(r.id,node.id),node,view}));
  const pins=new Map<string,string>();
  for(const control of view.controls)for(const [type,pin] of Object.entries(control.dependencies??{})){
   const old=pins.get(type);
   pins.set(type,old!==undefined&&old!==pin.revisionId?"":pin.revisionId);
  }
  const snap={view,doc,items,pins};
  snapshots.set(r.id,snap);
  if((latest.get(r.type)?.view.revision.version??-1)<r.version)latest.set(r.type,snap);
  for(const v of items){
   vertices.set(v.key,v);
   if(!byId.has(v.node.id))byId.set(v.node.id,[]);
   byId.get(v.node.id)!.push(v);
  }
 }
 for(const s of snapshots.values())for(const c of s.view.controls)for(const [type,p] of Object.entries(c.dependencies??{})){
  const r=snapshots.get(p.revisionId)?.view.revision;
  if(!r||r.type!==type||r.sha256!==p.sha256)s.pins.set(type,"");
 }
 const current=[...latest.values()].flatMap(s=>s.items);
 const active=new Set(current.map(v=>v.key));
 function resolve(id:string,revision?:string):Vertex|undefined{
  const s=revision?snapshots.get(revision):undefined;
  if(revision&&!s)return;
  const local=revision&&vertices.get(keyFor(revision,id));
  if(local)return local;
  const choices=(byId.get(id)??[]).filter(v=>{
   const r=v.view.revision;
   if(s?.pins.has(r.type))return s.pins.get(r.type)===r.id;
   if(s&&(latest.get(s.view.revision.type)!==s||s.pins.size||r.type===s.view.revision.type))return false;
   return active.has(v.key);
  });
  return choices.length===1?choices[0]:undefined;
 }
 for(const v of vertices.values()){
  const targets:Vertex[]=[];
  for(const id of new Set(v.node.links)){
   const to=resolve(id,v.view.revision.id);
   if(!to){broken.set(v.key,[...broken.get(v.key)??[],id]);continue;}
   targets.push(to);
   if(!incoming.has(to.key))incoming.set(to.key,[]);
   incoming.get(to.key)!.push(v);
  }
  outgoing.set(v.key,targets);
 }
 function walk(seeds:string[],reverse:boolean){
  const found=new Map<string,number>(),queue=seeds.map(key=>({key,d:0}));
  for(let i=0;i<queue.length;i++){
   const {key,d}=queue[i];
   if(found.has(key)||!vertices.has(key))continue;
   found.set(key,d);
   for(const v of (reverse?incoming:outgoing).get(key)??[]){
    if(reverse&&!active.has(v.key))continue;
    queue.push({key:v.key,d:d+1});
   }
  }
  return [...found].map(([key,distance])=>({item:vertices.get(key)!,distance}));
 }
 return {material,snapshots,latest,current,active,vertices,byId,incoming,outgoing,broken,resolve,walk};
}

export function affected(graph:Graph,revision:string,changes:string[]){
 const snap=graph.snapshots.get(revision);
 if(!snap||!changes.length)return [];
 const global=changes.some(k=>k.startsWith("DOCUMENT:")||k.startsWith("FILE:"));
 const seeds=snap.items.filter(v=>global||changes.includes(v.node.id)).map(v=>v.key);
 return graph.walk(seeds,true);
}

export function reviewTargets(plan:unknown,role:string){
 const row=(plan as {roles?:{role:string;state:string;pendingParts?:string[];retainedParts?:string[]}[]}|undefined)?.roles?.find(r=>r.role===role);
 if(row?.state!=="CHANGED"||!row.pendingParts?.length)return;
 return {pending:row.pendingParts,retained:row.retainedParts??[]};
}
const terms:Record<string,string>={
 API:"Программный интерфейс",UI:"Пользовательский интерфейс",ADR:"Запись архитектурного решения",
 QA:"Обеспечение качества",REST:"Архитектурный стиль взаимодействия систем",HTTP:"Протокол передачи гипертекста",
 JSON:"Текстовый формат обмена данными",BPMN:"Нотация моделирования бизнес-процессов",SDLC:"Жизненный цикл разработки",
 HTML:"Язык разметки веб-страниц",CSS:"Каскадные таблицы стилей",ТЗ:"Техническое задание",CI:"Непрерывная интеграция",
 PR:"Запрос на включение изменений",SQL:"Язык запросов к реляционным данным"
};
export function glossary(graph:Graph){
 const result=new Map<string,{definitions:Set<string>;items:Set<Vertex>}>();
 for(const v of graph.current){
  const text=v.node.title+"\n"+v.node.statement;
  for(const [key] of text.matchAll(/(?<![\p{L}\p{N}_])[А-ЯЁA-Z]{2,12}(?![\p{L}\p{N}_])/gu)){
   if(graph.byId.has(key))continue;
   if(!result.has(key))result.set(key,{definitions:new Set(),items:new Set()});
   result.get(key)!.items.add(v);
  }
  for(const [,name,key] of text.matchAll(/(?:^|[.!?;:]\s+|\n)([\p{L}][\p{L} -]{2,90})\s+\(([А-ЯЁA-Z]{2,12})\)/gmu))
   result.get(key)?.definitions.add(name.trim().toLowerCase());
  for(const [,key,name] of text.matchAll(/^([А-ЯЁA-Z]{2,12})\s+[—–-]\s+([^.;\n]{3,100})/gmu))
   result.get(key)?.definitions.add(name.trim().toLowerCase());
 }
 for(const [key,value] of result)if(!value.definitions.size&&Object.hasOwn(terms,key))value.definitions.add(terms[key]);
 return result;
}

// Resolve only IDs present in this run. Saved JSON, hashes and edit buffers stay untouched.
export const uuidPattern=/((?<![\p{L}\p{N}_])[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}(?![\p{L}\p{N}_]))/gu;
export type TaskName={label:string;description:string};
export function taskNames(detail:Detail,graph:Graph,stages:Record<string,string>,roles:Record<string,string>,operation:(key:string)=>string){
 const names=new Map<string,TaskName>();
 const steps=new Map(detail.route?.steps.map(s=>[s.id,s]));
 const stage=(key:string)=>stages[key]??key;
 for(const w of detail.work){
  const step=steps.get(w.activityId);
  const title=step?.name&&step.name!==step.operation?step.name:operation(w.operation);
  if(!title)continue;
  const label=[step?.artifactType&&stage(step.artifactType),title].filter(Boolean).join(" · ");
  names.set(w.taskId.toLowerCase(),{label,description:step?.role?roles[step.role]??step.role:""});
 }
 for(const {view,doc} of graph.snapshots.values()){
  const r=view.revision;
  const entry={label:(doc?.title||stage(r.type))+" · ред. "+r.version,description:stage(r.type)};
  names.set(r.id.toLowerCase(),entry);
  names.set(r.sourceTaskId.toLowerCase(),entry);
 }
 for(const reply of detail.passport?.replies??[]){
  const role=roles[reply.role]??reply.role;
  names.set(reply.taskId.toLowerCase(),{label:"Решение · "+role+" · "+stage(reply.type),description:reply.answer});
 }
 return names;
}
export function namedText(text:string,names:Map<string,TaskName>){
 return text.replace(uuidPattern,id=>names.get(id.toLowerCase())?.label??id);
}
