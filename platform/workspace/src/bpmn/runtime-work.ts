import type {Work,Route} from "./runtime-api.ts";
const pending=new Set(["PENDING","CLAIMED","UNKNOWN"]);
/** The runtime API is a snapshot, not an append-only event stream on the client. */
export function uniqueWork(rows:Work[]):Work[]{
 const byId=new Map<string,Work>();
 for(const row of rows)byId.set(row.taskId,row);
 return [...byId.values()];
}
export function splitWork(rows:Work[]){
 const all=uniqueWork(rows);
 return {current:all.filter(w=>pending.has(w.state)),history:all.filter(w=>!pending.has(w.state))};
}
export const agentRoles=["analyst","architect","lead","developer","qa","sdet","devops","operations"];
export function discussionRoles(raw:string|undefined){
 if(!raw)return ["architect","qa","analyst"];
 const [owner,reviewers,rounds,...extra]=raw.split(";");
 const peers=reviewers?.split(",")??[];
 if(extra.length||!["1","2"].includes(rounds)||!agentRoles.includes(owner)||!peers.length||peers.length>4||
  new Set(peers).size!==peers.length||peers.includes(owner)||peers.some(r=>!agentRoles.includes(r)))return [];
 return [...peers,owner];
}
export function activeConsultation(rows:Work[],route:Route|undefined,actor:string|undefined){
 if(!actor||!route?.steps.some(s=>s.operation==="agent.review"||s.operation==="collective.review"))return null;
 const matches=uniqueWork(rows).filter(w=>w.state==="PENDING"&&w.kind==="HUMAN"&&w.assignee===actor&&
   ["human.review","human.decide"].includes(w.operation)&&typeof w.inputs.artifact==="string")
  .map(work=>({work,step:route.steps.find(s=>s.id===work.activityId)}))
  .filter(x=>!!x.step&&(x.step.collectivePolicy?discussionRoles(x.step.collectivePolicy).length>0:x.step.artifactType==="requirements"&&["analyst","architect","qa"].includes(x.step.role)));
 return matches.length===1?{work:matches[0].work,role:matches[0].step!.role,teamRoles:discussionRoles(matches[0].step!.collectivePolicy)}:null;
}

export function workStatus(w:Work,actor:string|undefined,automatic:boolean,editable:boolean){
 if(w.state==="UNKNOWN")return {tone:"blocked",text:"Нужна проверка оператора"};
 if(w.state==="CLAIMED")return {tone:"live",text:"Выполняется"};
 if(w.kind==="HUMAN")return actor&&actor===w.assignee
  ?{tone:"mine",text:["human.review","human.decide"].includes(w.operation)?"Нужно ваше решение":"Ваше задание"}
  :{tone:"waiting",text:"Ожидает исполнителя"};
 if(!automatic)return {tone:editable?"mine":"waiting",text:editable?"Запустите шаг":"Ожидает запуска"};
 return {tone:"live",text:w.operation==="git.pr.await"?"Ожидает решения в GitHub":"В очереди"};
}
export function storyText(rows:Work[]){
 const story=rows.find(w=>w.operation==="kaneo.story.read"&&w.state==="COMPLETE")?.result.story;
 return typeof story==="string"?story.trim():"";
}

export function stageProgress(detail:import("./runtime-api.ts").Detail){
 const steps=detail.route?.steps??[];
 const byId=new Map(steps.map(s=>[s.id,s]));
 const work=uniqueWork(detail.work);
 return [...new Set(steps.map(s=>s.artifactType).filter(Boolean))].map(type=>{
  const rows=work.filter(w=>byId.get(w.activityId)?.artifactType===type);
  const owners=steps.filter(s=>s.artifactType===type);
  const owner=owners.find(s=>["agent.execute","human.produce"].includes(s.operation))??owners.find(s=>s.kind==="AGENT");
  const latest=detail.artifacts?.filter(a=>a.revision.type===type).sort((a,b)=>b.revision.version-a.revision.version)[0];
  const state=rows.some(w=>w.state==="UNKNOWN")?"Заблокировано":
   rows.some(w=>["PENDING","CLAIMED"].includes(w.state))&&detail.instance.state==="ACTIVE"?"В работе":
   latest?.status==="PUBLISHED"||latest?.status==="ACCEPTED"?"Принято":
   latest?.status==="STALE"?"Нужна повторная проверка":rows.length?"Начато":"Не достигнуто";
  return {type,owner,state};
 });
}

import {parseArtifact} from "./artifact-document.ts";
import type {Detail} from "./runtime-api.ts";

/** Display only files from the exact latest revision, never a partial private draft. */
export function productProgress(detail:Detail){
 const work=uniqueWork(detail.work);
 function stage(type:string){
   const view=(detail.artifacts??[]).filter(a=>a.revision.type===type).sort((a,b)=>b.revision.version-a.revision.version)[0];
   const raw=view&&work.find(w=>w.taskId===view.revision.sourceTaskId&&w.state==="COMPLETE")?.result.artifact;
   const doc=typeof raw==="string"?parseArtifact(raw):null;
   const files=doc?.stepId===type?Object.entries(doc.files):[];
   const accepted=!!view&&["ACCEPTED","PUBLISHED"].includes(view.status);
   const state=accepted?"Принято":view?.status==="STALE"?"Устарело":view?"На проверке":"Нет редакции";
   return {type,version:view?.revision.version,hash:view?.revision.sha256,files,accepted,state};
 }
 const code=stage("code"),tests=stage("automated-tests");
 const commit=work.filter(w=>w.operation==="git.commit"&&w.state==="COMPLETE").at(-1);
 const latest=work.filter(w=>w.operation==="sandbox.test").at(-1);
 const pin=commit?.result._sdd as {codeSha256?:string;testsSha256?:string}|undefined;
 const receipt=(latest?.result._sdd as {receipt?:{runId:string;commitSha:string;receiptId:string;status:string}}|undefined)?.receipt;
 const sha=commit?.result.headSha;
 const bound=!!(code.accepted&&tests.accepted&&code.hash&&tests.hash&&commit&&latest&&latest.state==="COMPLETE"&&
   work.indexOf(latest)>work.indexOf(commit)&&typeof sha==="string"&&/^[a-f0-9]{40}$/.test(sha)&&
   pin?.codeSha256===code.hash&&pin?.testsSha256===tests.hash&&receipt?.runId===detail.instance.id&&
   receipt.commitSha===sha&&receipt.receiptId&&receipt.receiptId===latest.result.receipt&&receipt.status===latest.result.verdict);
 const checked=bound&&receipt?.status==="PASS";
 const ready=work.filter(w=>w.operation==="product.ready"&&w.state==="COMPLETE").at(-1);
 const release=detail.instance.state==="ENDED"&&ready?.result.verdict==="READY";
 return {code,tests,checked,release,verification:checked?"Сборка прошла":bound&&receipt?.status==="FAIL"?"Сборка не прошла":
   latest?.state==="CLAIMED"?"Выполняется":latest?"Нет подтверждения":"Ещё не запускали"};
}
