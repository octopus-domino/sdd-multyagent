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

// Resample entire orders to keep page, repair and request costs correlated.
// No synthetic zero-cost orders for missing reports or unknown task identities.
export function forecast(plan:{task:RouteStep;high:number;unit:number}[],history:Usage[],budget:number){
 const buckets=new Map<string,Usage[]>();
 for(const u of history)if(u.taskKey){
  const key=JSON.stringify([u.stage,u.taskKey]);
  const group=buckets.get(key)??[];group.push(u);buckets.set(key,group);
 }
 const seen=new Map<string,number[]>(),excluded=new Set<string>();
 const key=(stage:string,operation:string)=>JSON.stringify([stage,operation]);
 for(const group of buckets.values()){
  const main=group.find(u=>!["artifact.part","context.expand","artifact.repair","format.repair"].includes(u.operation));
  if(!main)continue;
  const id=key(main.stage,main.operation);
  if(group.some(u=>u.input==null||u.output==null||u.unconfirmed||u.calls<1)){excluded.add(id);continue;}
  const values=seen.get(id)??[];
  values.push(group.reduce((sum,u)=>sum+u.input!+u.output!,0));seen.set(id,values);
 }
 const tasks=plan.filter(p=>p.high>0);
 const sets=tasks.map(p=>seen.get(key(p.task.artifactType,p.task.operation))??[]);
 const incomplete=tasks.filter(p=>excluded.has(key(p.task.artifactType,p.task.operation))).length;
 const fallback=sets.filter(s=>!s.length).length;
 const sparse=sets.filter(s=>s.length>0&&s.length<3).length;
 // If no order is measured, the interval in estimates is the only defensible forecast.
 if(!tasks.length||fallback===tasks.length)return;
 let state=0x5dd;
 const totals:number[]=[];
 for(let i=0;i<512;i++){
  let sum=0;
  for(let j=0;j<sets.length;j++){
   state=(Math.imul(state,1664525)+1013904223)>>>0;
   const samples=sets[j];
   sum+=samples.length?samples[Math.floor((state/4294967296)*samples.length)]:tasks[j].high*tasks[j].unit;
  }
  totals.push(sum);
 }
 totals.sort((a,b)=>a-b);
 return {median:totals[255],p90:totals[460],fallback,sparse,incomplete,orders:tasks.length,
  over:budget>=0?Math.round(totals.filter(n=>n>budget).length*100/totals.length):undefined};
}

export function modelCosts(history:Usage[]){
 const rows=new Map<string,{stage:string;role:string;model:string;calls:number;tokens:number;missing:number;repairs:number;repeats:number;priorFailure:number;unknown:number}>();
 for(const u of history){
  const id=JSON.stringify([u.stage,u.role,u.model]);
  const row=rows.get(id)??{stage:u.stage,role:u.role,model:u.model??"Не указана",calls:0,tokens:0,missing:0,repairs:0,repeats:0,priorFailure:0,unknown:0};
  row.calls+=u.calls;row.tokens+=(u.input??0)+(u.output??0);
  if(u.input==null||u.output==null)row.missing+=u.calls;
  if(["artifact.repair","format.repair"].includes(u.operation))row.repairs+=u.calls;
  if(u.previousFailure)row.priorFailure+=u.calls;
  row.unknown+=u.unconfirmed??0;row.repeats+=u.trace?.repeats??0;
  rows.set(id,row);
 }
 return [...rows.values()].sort((a,b)=>b.tokens-a.tokens);
}

// Attribute outcomes only to the exact producer and signed revision.
export function skillOutcomes(d:Detail){
 const tasks=new Map(d.work.map(w=>[w.taskId,w]));
 const groups=new Map<string,{stage:string;role:string;version:number;skill:string;profile:string;count:number;accepted:number;rejected:number;stale:number}>();
 for(const {revision:r,status,controls} of d.artifacts){
  const task=tasks.get(r.sourceTaskId);
  const meta=task?.result._sdd as {artifactSha256?:string;artifactType?:string;role?:string;modelProfile?:string;
   inference?:{skillIds?:unknown;practiceVersion?:number}}|undefined;
  const ids=meta?.inference?.skillIds;
  if(task?.state!=="COMPLETE"||!Array.isArray(ids)||meta?.artifactSha256!==r.sha256||meta.artifactType!==r.type)continue;
  const role=meta.role??r.author,version=meta.inference?.practiceVersion??0,profile=meta.modelProfile??"";
  for(const skill of new Set(ids)){
   if(typeof skill!=="string"||!skill)continue;
   const key=JSON.stringify([r.type,role,version,profile,skill]);
   const row=groups.get(key)??{stage:r.type,role,version,skill,profile,count:0,accepted:0,rejected:0,stale:0};
   row.count++;
   if(status==="STALE")row.stale++;
   else if(["VALIDATION_FAILED","REJECTED"].includes(status))row.rejected++;
   else if(["ACCEPTED","PUBLISHED"].includes(status)||controls.some(c=>c.kind==="artifact.accept"))row.accepted++;
   groups.set(key,row);
  }
 }
 return [...groups.values()].sort((a,b)=>b.rejected-a.rejected||b.count-a.count);
}
