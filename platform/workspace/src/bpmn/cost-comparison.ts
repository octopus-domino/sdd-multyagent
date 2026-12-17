export type StageValue={stage:string;calls:number;tokens:number;unknown:number};
function index(rows:StageValue[]){
 const result=new Map<string,StageValue>();
 if(!Array.isArray(rows)||!rows.length)throw Error();
 for(const r of rows){
   if(typeof r.stage!=="string"||!r.stage||result.has(r.stage)||
      [r.calls,r.tokens,r.unknown].some(n=>!Number.isSafeInteger(n)||n<0)||r.unknown>r.calls)throw Error();
   result.set(r.stage,r);
 }
 return result;
}
export function compareStages(current:StageValue[],reference:StageValue[]){
 const a=index(current),b=index(reference);
 return [...new Set([...a.keys(),...b.keys()])].map(stage=>{
   const row=a.get(stage),ref=b.get(stage);
   const delta=row&&ref&&row.calls&&ref.calls&&!row.unknown&&!ref.unknown?row.tokens-ref.tokens:null;
   return {stage,before:ref?.tokens,current:row?.tokens,delta};
 });
}

import type {Detail} from "./runtime-api.ts";
export type QualitySample={stage:string;digest:string;checks:string[];accepted:number;models:string[];publication:string;story:string};
export function qualitySamples(detail:Detail):QualitySample[]{
 const story=detail.work.find(w=>w.operation==="kaneo.story.read"&&w.state==="COMPLETE");
 const byStage=new Map<string,QualitySample>();
 const versions=new Map<string,number>();
 const ids=new Set<string>();
 for(const {revision:r,controls,status} of detail.artifacts){
   if(ids.has(r.id)||!["ACCEPTED","PUBLISHED"].includes(status)&&!controls.some(c=>c.kind==="artifact.accept"))continue;
   ids.add(r.id);
   const item=byStage.get(r.type);
   const accepted=(item?.accepted??0)+1;
   if(item&&(versions.get(r.type)??0)>=r.version){item.accepted=accepted;continue;}
   versions.set(r.type,r.version);
   const models=[...new Set((detail.passport?.usage??[]).filter(u=>u.stage===r.type).map(u=>u.model??""))].sort();
   byStage.set(r.type,{stage:r.type,digest:r.sha256,accepted,models,
     publication:detail.publication.compiledSha256,story:story?.inputSha256??"",
     checks:controls.map(c=>c.kind).sort()});
 }
 return [...byStage.values()];
}
export function qualityMatch(now:QualitySample[],old:unknown,stage:string):string{
 if(!Array.isArray(old))return "Нет снимка контроля";
 const a=now.find(s=>s.stage===stage);
 const matches=old.filter(s=>s?.stage===stage);
 if(!a||matches.length!==1)return "Нет пары принятых редакций";
 const b=matches[0];
 if(!a.story||!a.publication||!a.digest||a.story!==b.story||a.publication!==b.publication)return "Другой вход или маршрут";
 if(a.accepted!==b.accepted)return "Разное число принятых редакций";
 if(!a.models.length||a.models.includes("")||JSON.stringify(a.models)!==JSON.stringify(b.models))return "Профили не сопоставлены";
 if(!a.checks.length||JSON.stringify(a.checks)!==JSON.stringify(b.checks))return "Проверки не совпадают";
 return a.digest===b.digest?"Тот же результат и виды проверок":"Нужно сравнить содержание";
}
/** Permit a publication change only as a labelled comparison with the same accepted evidence. */
export function routeMatch(current:QualitySample[],baseline:unknown,stage:string){
 const row=current.find(x=>x.stage===stage);
 if(!row||!Array.isArray(baseline))return false;
 const matches=baseline.filter(x=>x?.stage===stage);
 if(matches.length!==1)return false;
 const old=matches[0];
 return !!(old.publication&&row.publication&&row.publication!==old.publication&&
   row.story&&row.story===old.story&&row.digest&&row.digest===old.digest&&row.accepted===old.accepted&&
   row.models.length&&!row.models.includes("")&&JSON.stringify(row.models)===JSON.stringify(old.models)&&
   row.checks.length&&JSON.stringify(row.checks)===JSON.stringify(old.checks));
}
export function readCostFile(report:{schemaVersion:number;stages:StageValue[]}){
 if(![1,2,3,4].includes(report.schemaVersion))throw Error();
 index(report.stages);
 return report.stages;
}
