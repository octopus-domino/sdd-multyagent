import {coverage} from "./delivery.ts";
import {projectGraph} from "./project-graph.ts";
import type {Detail,Usage} from "./runtime-api.ts";

export const targets={
 resume:{minutes:120,calls:50,tokens:3000000,formats:3},
 clean:{minutes:60,calls:20,tokens:1000000,formats:0}
};
function spend(entries:Usage[]){
 let calls=0,tokens=0,formats=0,pages=0,missing=0,repeatedBytes=0,unknownSizes=0;
 const errors=new Map<string,number>();
 for(const e of entries){
  calls+=e.calls;
  if(e.operation==="format.repair")formats+=e.calls;
  if(e.operation==="artifact.part")pages+=e.calls;
  if(e.input==null||e.output==null||e.unconfirmed)missing+=e.calls;
  // input already includes the cached portion.
  tokens+=(e.input??0)+(e.output??0);
  repeatedBytes+=e.trace?.earlierBytes??0;
  unknownSizes+=e.trace?.unknownPageSizes??0;
  if(e.previousFailure&&e.taskKey){
   const key=JSON.stringify([e.taskKey,e.previousFailure]);
   errors.set(key,(errors.get(key)??0)+1);
  }
 }
 return {calls,tokens,formats,pages,missing,repeatedBytes,unknownSizes,
  recurring:[...errors.values()].filter(n=>n>1).length};
}
export function benchmark(detail:Detail,stages:string[],graph=projectGraph(detail),proof=coverage(detail,graph)){
 const ledger=detail.passport?.usage??[];
 const total=spend(ledger);
 const groups=new Map<string,Usage[]>(stages.map(s=>[s,[]]));
 for(const e of ledger){
  const key=groups.has(e.stage)?e.stage:"other";
  if(!groups.has(key))groups.set(key,[]);
  groups.get(key)!.push(e);
 }
 const rows=[...groups].map(([stage,entries])=>{
  const snap=graph.latest.get(stage);
  const accepted=!!snap&&["ACCEPTED","PUBLISHED"].includes(snap.view.status);
  const count=accepted?snap.items.length:0;
  const cost=spend(entries);
  const broken=snap?.items.filter(v=>graph.broken.has(v.key)||
    graph.outgoing.get(v.key)?.some(to=>!graph.active.has(to.key))).length??0;
  const incomplete=!!snap&&(!snap.doc||!snap.items.length||
    [...snap.pins].some(([key,id])=>!id||id!==graph.latest.get(key)?.view.revision.id));
  return {stage,accepted,count,broken,incomplete,...cost,
   perObject:count&&entries.length&&!cost.missing?Math.ceil(cost.tokens/count):null};
 });
 const passed=proof.rows.filter(row=>row.status==="Выполнен").length;
 const accepted=rows.filter(row=>stages.includes(row.stage)&&row.accepted).length;
 const evidence=detail.instance.state==="ENDED"&&stages.length>0&&accepted===stages.length&&
  rows.every(r=>!r.broken&&!r.incomplete)&&!!proof.sha&&!!proof.receipt&&
  passed>0&&passed===proof.rows.length&&!proof.missing.length&&
  proof.rows.every(row=>row.requirements.length>0);
 const measured=total.calls>0&&!total.missing;
 const clock=detail.clock;
 const timed=!!clock&&Number.isSafeInteger(clock.automaticMs)&&clock.automaticMs>=0&&clock.humanOnlyMs>=0&&
  clock.automaticMs+clock.humanOnlyMs===clock.elapsedMs;
 function compare(t:typeof targets.clean):"OVER"|"UNKNOWN"|"WITHIN"{
  if(timed&&clock.automaticMs>t.minutes*60000||total.tokens>t.tokens||total.calls>t.calls||total.formats>t.formats)return "OVER";
  return measured&&evidence&&timed?"WITHIN":"UNKNOWN";
 }
 return {version:2,clock:timed?clock:null,rows,total,accepted,passed,scenarios:proof.rows.length,uncovered:proof.missing.length,
  evidence,measured,resume:compare(targets.resume),clean:compare(targets.clean)};
}
