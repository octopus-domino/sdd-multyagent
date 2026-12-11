import type {Work} from "./runtime-api.ts";
import {uniqueWork} from "./runtime-work.ts";

export const defaults={inputBytes:"240000",reviewTokens:"2048",verifyChanges:"true",targetedReview:"true"};
export function changePolicy(settings:Record<string,unknown>,key:string,value:string){
 if(key==="contextMode"&&value==="LEGACY")return {};
 const next:Record<string,unknown>={...defaults,...settings,[key]:value};
 if(next.contextMode!=="COMPACT"||!next.fullStages)delete next.fullStages;
 return next;
}
type Check={target:string;status:string;reason:string;id:string};
type Receipt={mode:string;originalBytes:number;requestBytes:number;indexedNodes:number;role:string;outputBudget:number;storyRevision:string};
type Meta={storySettings?:Record<string,string>;artifactType?:string;reusedOpinionTaskId?:string;
 inference?:{context?:Receipt;checks?:Check[]}};
export function contextSummary(work:Work[]){
 const rows=uniqueWork(work).filter(w=>w.state==="COMPLETE");
 const meta=(w:Work)=>w.result._sdd as Meta|undefined;
 const pin=rows.find(w=>w.operation==="knowledge.pin");
 const policy=pin?meta(pin)?.storySettings:undefined;
 let reused=0,bytes=0,original=0,indexed=0;
 const calls=rows.flatMap(w=>{
  const m=meta(w);
  if(m?.reusedOpinionTaskId){reused++;return [];}
  const receipt=m?.inference?.context;
  if(!receipt)return [];
  bytes+=receipt.requestBytes;
  original+=receipt.originalBytes;
  indexed+=receipt.indexedNodes;
  return [{...receipt,task:w.taskId,type:m?.artifactType??"",checks:m?.inference?.checks??[]}];
 });
 return {policy,calls,reused,bytes,original,indexed};
}
