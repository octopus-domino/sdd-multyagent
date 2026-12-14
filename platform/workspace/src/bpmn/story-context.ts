import type {Work} from "./runtime-api.ts";
import {uniqueWork} from "./runtime-work.ts";

export const defaults={inputBytes:"240000",reviewTokens:"2048",verifyChanges:"true",targetedReview:"true"};
export function changePolicy(settings:Record<string,unknown>,key:string,value:string){
 if(key==="contextMode"&&value==="LEGACY")return {};
 const next:Record<string,unknown>={...defaults,...settings,[key]:value};
 if(next.contextMode!=="COMPACT")delete next.strategy;
 if(next.contextMode!=="COMPACT"||!next.fullStages)delete next.fullStages;
 return next;
}
type Check={target:string;status:string;reason:string;id:string};
type Receipt={strategy?:string;graphApplied?:boolean;baselineBytes?:number;candidateBytes?:number;candidateIndexed?:number;estimateExceeded?:boolean;estimatedTokens?:number;parts?:Record<string,number>;boardBytes?:number;inheritedDecisions?:number;mode:string;originalBytes:number;requestBytes:number;indexedNodes:number;role:string;outputBudget:number;storyRevision:string};
type Meta={reviewReason?:string;unaffectedChanges?:string[];role?:string;storySettings?:Record<string,string>;artifactType?:string;reusedOpinionTaskId?:string;
 inference?:{context?:Receipt;checks?:Check[]}};
export function contextSummary(work:Work[]){
 const rows=uniqueWork(work).filter(w=>w.state==="COMPLETE");
 const meta=(w:Work)=>w.result._sdd as Meta|undefined;
 const pin=rows.find(w=>w.operation==="knowledge.pin");
 const policy=pin?meta(pin)?.storySettings:undefined;
 const carried:{task:string;role:string;changes:string[]}[]=[];
 let reused=0,bytes=0,original=0,indexed=0;
 const calls=rows.flatMap(w=>{
  const m=meta(w);
  if(m?.reusedOpinionTaskId){
   reused++;
   if(m.unaffectedChanges)carried.push({task:w.taskId,role:m.role??"",changes:m.unaffectedChanges});
   return [];
  }
  const receipt=m?.inference?.context;
  if(!receipt)return [];
  bytes+=receipt.requestBytes;
  original+=receipt.originalBytes;
  indexed+=receipt.indexedNodes;
  return [{...receipt,reason:m?.reviewReason,task:w.taskId,type:m?.artifactType??"",checks:m?.inference?.checks??[]}];
 });
 return {policy,calls,carried,reused,bytes,original,indexed};
}

/** One completed routing decision references only the reviews for that exact producer. */
export function reviewRounds(work:Work[]){
 const rows=uniqueWork(work).filter(w=>w.state==="COMPLETE");
 const byId=new Map(rows.map(w=>[w.taskId,w]));
 return rows.flatMap(w=>{
  if(w.operation!=="collective.plan")return [];
  const plan=w.result._sdd as Record<string,unknown>|undefined;
  if(!Array.isArray(plan?.reviewTaskIds))return [];
  let fresh=0,reused=0;
  for(const id of new Set(plan.reviewTaskIds)){
   const r=byId.get(id);
   const meta=r?.result._sdd as Record<string,unknown>|undefined;
   if(r?.operation!=="collective.review"||!meta||meta.producerTaskId!==plan.producerTaskId)continue;
   if(meta.reusedOpinionTaskId)reused++;
   else if(meta.inference)fresh++;
  }
  return [{id:w.taskId,type:String(plan.artifactType??""),fresh,reused,round:Number(plan.integrationRounds??0)+1,
   integrate:w.result.reviewAction==="INTEGRATE",reason:String(plan.routingReason??""),issues:Array.isArray(plan.issues)?plan.issues.length:0}];
 }).reverse();
}
