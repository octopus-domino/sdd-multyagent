import type {Detail,Usage,RouteStep} from "./runtime-api.ts";
import type {Choice} from "./decisions.ts";

export function profile(history:Usage[],step:RouteStep,base:number){
 const stage=history.filter(u=>u.stage===step.artifactType);
 const keys=new Set(stage.filter(u=>u.operation===step.operation&&u.taskKey).map(u=>u.taskKey));
 // Include follow-up pages and repairs only where the ledger binds them to the same order.
 const related=stage.filter(u=>u.operation===step.operation||u.taskKey&&keys.has(u.taskKey)&&
  ["artifact.part","context.expand","artifact.repair","format.repair"].includes(u.operation));
 const samples=related.filter(u=>u.input!=null&&u.output!=null&&u.calls>0);
 const orders=new Map<string,number>();
 for(const s of related)if(s.taskKey)orders.set(s.taskKey,(orders.get(s.taskKey)??0)+s.calls);
 const counts=[...orders.values()].sort((a,b)=>a-b);
 const observed=samples.reduce((n,u)=>n+u.calls,0);
 const per=samples.map(u=>({value:Math.ceil(((u.input??0)+(u.output??0))/u.calls),weight:u.calls})).sort((a,b)=>a.value-b.value);
 function quantile(q:number){
  let n=0;for(const row of per){n+=row.weight;if(n>=q*observed)return row.value;}return base;
 }
 return {observed,median:quantile(.5),p90:quantile(.9),samples:samples.length,
  calls90:counts[Math.ceil(counts.length*.9)-1]??0,missing:related.length-samples.length};
}
export function mine(d:Detail){
 const byStage=new Map<string, {steps:number;attempts:number;repairs:number;replay:number;rejects:number;passes:number;calls:number;tokens:number;missing:number;cached:number;repeats:number;failures:Map<string,number>}>();
 const stages=new Map(d.route?.steps.map(s=>[s.id,s.artifactType]));
 function get(stage:string){
  const row=byStage.get(stage)??{steps:0,attempts:0,repairs:0,replay:0,rejects:0,passes:0,calls:0,tokens:0,missing:0,cached:0,repeats:0,failures:new Map<string,number>()};
  byStage.set(stage,row);return row;
 }
 for(const w of d.work){
  const m=w.result._sdd as {artifactType?:string;reviewRoute?:string}|undefined;
  const row=get(stages.get(w.activityId)||m?.artifactType||"other");
  if(w.state==="COMPLETE")row.steps++;
  row.attempts+=Math.max(0,(w.attempts??0)-1);
  if(w.failureCode)row.failures.set(w.failureCode,(row.failures.get(w.failureCode)??0)+1);
  if(["collective.integrate","agent.rework","human.rework"].includes(w.operation))row.repairs++;
  if(["REPLAY","EXACT","INDEPENDENT","LAYOUT"].includes(m?.reviewRoute??""))row.replay++;
  if(w.operation==="artifact.validate"||w.operation==="sandbox.test"){
   if(w.result.verdict==="FAIL")row.rejects++;
   if(w.result.verdict==="PASS")row.passes++;
  }
 }
 for(const u of d.passport?.usage??[]){
  const row=get(u.stage||"other");
  row.calls+=u.calls;row.repeats+=u.trace?.repeats??0;
  row.tokens+=(u.input??0)+(u.output??0);row.cached+=u.cached??0;
  if(u.input==null||u.output==null)row.missing+=u.calls;
  if(u.previousFailure)row.failures.set(u.previousFailure,(row.failures.get(u.previousFailure)??0)+1);
 }
 return [...byStage].map(([stage,r])=>({stage,...r,top:[...r.failures].sort((a,b)=>b[1]-a[1])[0]?.[0],
  advice:r.missing?"Проверить телеметрию":r.attempts?"Разобрать повторные попытки":r.rejects?"Проверить критерии до передачи":r.repeats?"Проверить повторные чтения":r.repairs>1?"Сопоставить замечания повторных ревью":""
 })).sort((a,b)=>b.tokens-a.tokens);
}
export function controlsDelta(a:Choice[],b:Choice[]){
 return b.map(c=>{
  const prior=a.find(x=>x.facts.phase===c.facts.phase&&x.facts.stage===c.facts.stage);
  return {stage:c.facts.stage,phase:c.facts.phase,added:c.controls.filter(s=>!prior?.controls.includes(s)),removed:prior?.controls.filter(s=>!c.controls.includes(s))??[],
   risk:prior?.facts.risk!==c.facts.risk,expert:prior?.rule.review!==c.rule.review||prior?.rule.generation!==c.rule.generation,method:prior?.rule.method!==c.rule.method};
 }).filter(x=>x.added.length||x.removed.length||x.risk||x.expert||x.method);
}
