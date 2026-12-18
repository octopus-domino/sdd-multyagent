import type {Usage,Work} from "./runtime-api.ts";
import {uniqueWork} from "./runtime-work.ts";

export const defaults={inputBytes:"240000",reviewTokens:"2048",verifyChanges:"true",targetedReview:"true"};
export function changePolicy(settings:Record<string,unknown>,key:string,value:string){
 if(key==="contextMode"&&value==="LEGACY")return {};
 const next:Record<string,unknown>={...defaults,...settings,[key]:value};
 if(next.contextMode!=="COMPACT"){delete next.strategy;delete next.adaptive;}
 if(key==="mcpReads"&&!value)delete next.mcpReads;
 if(next.strategy==="OBJECT"){
  if(!next.mcpReads)next.mcpReads="16";
  delete next.fullStages;
 }
 if(next.strategy!=="OBJECT")delete next.modelPin;
 if(next.strategy!=="GRAPH"||next.mcpReads)delete next.expand;
 if(next.contextMode!=="COMPACT"||!next.fullStages)delete next.fullStages;
 return next;
}
type Check={target:string;status:string;reason:string;id:string};
export function budgetPause(w:Work){
 return w.state==="PENDING"&&w.kind==="AGENT"&&["operation-token-limit","story-token-limit","stage-token-limit","missing-token-usage"].includes(w.failureCode??"");
}
export function budgetTotals(rows:Usage[]){
 const stages=new Map<string,number>();
 let total=0,unknown=0;
 for(const r of rows){
  if(r.input==null||r.output==null){unknown+=r.calls;continue;}
  const tokens=r.input+r.output;
  total+=tokens;
  stages.set(r.stage,(stages.get(r.stage)??0)+tokens);
 }
 return {total,unknown,stages:[...stages]};
}
type Receipt={session_fresh?:number;session_resume?:number;session_review?:number;session_compact?:number;session_fallback?:number;
 sessionInstructionBytes?:number;sessionPageHits?:number;sessionPageBytes?:number;productDelivered?:string[];productSnapshot?:string;productAccess?:string;productStages?:string[];productCacheHits?:number;productExtraObjects?:number;toolLimit?:number;derivedCount?:number;graphOperations?:number;graphUpdates?:number;graphRows?:number;graphSavedBytes?:number;productRefs?:string[];readRefs?:string[];modelChanges?:string[];inlineRefs?:string[];indexRefs?:string[];formalCount?:number;nodeCount?:number;refsTruncated?:boolean;modelPin?:string;changeCount?:number;route?:string;prefetched?:number;repairCalls?:number;inlineBytes?:number;mcpObjects?:number;mcpCalls?:number;mcpBytes?:number;objectCount?:number;partCount?:number;resumedParts?:number;partCalls?:number;partBytes?:number;indexedLocal?:string[];expandedIds?:string[];expansionBytes?:number;strategy?:string;graphApplied?:boolean;baselineBytes?:number;candidateBytes?:number;candidateIndexed?:number;estimateExceeded?:boolean;estimatedTokens?:number;parts?:Record<string,number>;boardBytes?:number;inheritedDecisions?:number;mode:string;originalBytes:number;requestBytes:number;indexedNodes:number;role:string;outputBudget:number;storyRevision:string};
type Meta={objectDelta?:string[];reviewReason?:string;unaffectedChanges?:string[];role?:string;storySettings?:Record<string,string>;artifactType?:string;reusedOpinionTaskId?:string;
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
  bytes+=receipt.requestBytes+(receipt.expansionBytes??0)+(receipt.partBytes??0);
  original+=receipt.originalBytes;
  indexed+=receipt.indexedNodes;
  return [{...receipt,delta:m?.objectDelta,reason:m?.reviewReason,task:w.taskId,type:m?.artifactType??"",checks:m?.inference?.checks??[]}];
 });
 const graphExchange=calls.filter(c=>c.graphRows!=null||c.graphOperations!=null)
  .map(({task,type,role,graphRows,graphSavedBytes,graphOperations,graphUpdates})=>
   ({task,type,role,graphRows,graphSavedBytes,graphOperations,graphUpdates}));
 const continuity=calls.flatMap(c=>{
  const fresh=c.session_fresh??0,resumed=(c.session_resume??0)+(c.session_review??0);
  const compact=c.session_compact??0,fallback=c.session_fallback??0;
  if(!fresh&&!resumed&&!compact&&!fallback)return [];
  return [{task:c.task,type:c.type,role:c.role,fresh,resumed,compact,fallback,pages:c.sessionPageHits??0,
   pageBytes:c.sessionPageBytes??0,instructionBytes:c.sessionInstructionBytes??0}];
 });
 const library=calls.flatMap(c=>{
  if(!c.productSnapshot||!c.productStages?.length)return [];
  const available=c.productAccess==="READ_ONLY"?c.productStages:[];
  const delivered=available.filter(stage=>c.productDelivered?.includes(stage));
  return [{task:c.task,type:c.type,role:c.role,snapshot:c.productSnapshot,available,delivered}];
 });
 return {policy,calls,carried,reused,bytes,original,indexed,graphExchange,library,continuity};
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

/** Only paired packets belong in the byte comparison. Gateway usage includes all metered calls. */
export function stageCosts(work:Work[],usage:Usage[],stages:string[]){
 const {calls}=contextSummary(work);
 const rows=uniqueWork(work).filter(w=>w.state==="COMPLETE");
 return stages.map(stage=>{
  const selected=calls.filter(c=>c.type===stage&&c.baselineBytes!==undefined&&c.candidateBytes!==undefined);
  const sum=(f:(c:typeof selected[number])=>number)=>selected.reduce((a,c)=>a+f(c),0);
  const measured=usage.filter(r=>r.stage===stage);
  const totals=budgetTotals(measured);
  const reused=rows.filter(w=>{
   const meta=w.result._sdd as Meta|undefined;
   return meta?.artifactType===stage&&meta.reusedOpinionTaskId;
  }).length;
  return {stage,paired:selected.length,roleBytes:sum(c=>c.baselineBytes!),graphBytes:sum(c=>c.candidateBytes!),
   sentBytes:sum(c=>c.requestBytes+(c.expansionBytes??0)+(c.partBytes??0)),reused,calls:measured.reduce((a,r)=>a+r.calls,0),
   unknown:totals.unknown,tokens:totals.total,expanded:measured.filter(r=>r.operation==="context.expand").reduce((n,r)=>n+r.calls,0)};
 });
}

/** Match the server's whitelist. An uncertain inference, external write or running claim never qualifies. */
export function rejectedDraft(w:Work){
 const code=w.failureCode??"";
 return w.kind==="AGENT"&&w.state==="UNKNOWN"&&(w.attempts??0)>0&&
  (["agent.rework","agent.integrate","collective.integrate"].includes(w.operation)&&
    (code==="bpmn-collective-resolution-unproven"||/^bpmn-agent-patch-(recovery|unread|rewrite|invalid|json|format|hash|field|node|node-(exists|missing|relation|link-state|set|delta|facts|value|duplicate|shape|empty|dangling)|kind|partial|scope|file|capacity|no-change)$/.test(code))||
   code.startsWith("bpmn-collective-reply-")||code.startsWith("bpmn-assembly-")||code==="codex-answer-too-long"||code.endsWith("-codex-answer-too-long")||
    ["bpmn-agent-artifact-invalid","bpmn-agent-assembled-artifact-limit"].includes(code));
}
export function adapterStopped(w:Work){
 return w.kind==="AGENT"&&w.state==="UNKNOWN"&&(w.attempts??0)>0&&/^model-gateway-http-(504-codex-adapter-http-504-codex-(idle-)?timeout|502-codex-adapter-http-502-codex-exit-(error|[a-z]+-n?[0-9]{1,10}))$/.test(w.failureCode??"");
}
export function configurationOpen(availability:string,steps:Work[]){
 const pending=steps.filter(w=>!["COMPLETE","CANCELLED"].includes(w.state));
 return ["READY","ENABLED"].includes(availability)&&pending.length>0&&pending.every(w=>
  w.kind==="HUMAN"&&w.state==="PENDING"||budgetPause(w)||pending.length===1&&(adapterStopped(w)||rejectedDraft(w)||w.kind==="SERVICE"&&w.state==="UNKNOWN"&&w.failureCode==="snapshot-capacity"&&["sandbox.test","artifact.validate"].includes(w.operation)));
}

// An accepted revision can span several policy versions. Count its cost once across the entire stage.
export function objectCosts(usage:Usage[],artifacts:import("./runtime-api.ts").ArtifactRevisionView[],work:Work[]){
 const rows=usage.filter(r=>r.operation!=="consultation");
 function totals(group:Usage[]){
  const sum=(field:"calls"|"requestBytes"|"mcpCalls"|"mcpBytes"|"unconfirmed")=>group.reduce((a,r)=>a+(r[field]??0),0);
  const {total,unknown}=budgetTotals(group);
  return {calls:sum("calls"),unconfirmed:sum("unconfirmed"),missing:unknown,tokens:total,
   legacyCalls:group.filter(r=>!r.epoch).reduce((a,r)=>a+r.calls,0),
   requestBytes:sum("requestBytes"),mcpCalls:sum("mcpCalls"),mcpBytes:sum("mcpBytes")};
 }
 const versions=[...new Set(rows.map(r=>r.epoch??null))].flatMap(epoch=>{
  const version=rows.filter(r=>(r.epoch??null)===epoch);
  return [...new Set(version.map(r=>r.strategy??null))].map(strategy=>{
   const selected=version.filter(r=>(r.strategy??null)===strategy);
   return {epoch,strategy,...totals(selected),stages:[...new Set(selected.map(r=>r.stage))]
    .map(stage=>({stage,...totals(selected.filter(r=>r.stage===stage))}))};
  });
 });
 const accepted=artifacts.filter(a=>["ACCEPTED","PUBLISHED"].includes(a.status)||a.controls.some(c=>c.kind==="artifact.accept"));
 const stages=[...new Set([...rows.map(r=>r.stage),...accepted.map(a=>a.revision.type)])].map(stage=>{
  const cost=totals(rows.filter(r=>r.stage===stage));
  const count=new Set(accepted.filter(a=>a.revision.type===stage).map(a=>a.revision.id)).size;
  let freshObjects=0,authorReviews=0,independent=0,generated=0;
  const retained=uniqueWork(work).reduce((n,w)=>{
   const m=w.result._sdd as {artifactType?:string;retainedObjects?:Record<string,string>;reviewRoute?:string;
    reusedOpinionTaskId?:string;objectReviews?:Record<string,{mode:string}>;inference?:{generatedChecks?:string[]}}|undefined;
   if(w.state!=="COMPLETE"||m?.artifactType!==stage)return n;
   if(m.reviewRoute==="RULES")return n;
   if(m.reusedOpinionTaskId){if(m.reviewRoute==="INDEPENDENT")independent++;return n;}
   if(m.reviewRoute==="AUTHOR")authorReviews++;
   generated+=m.inference?.generatedChecks?.length??0;
   freshObjects+=Object.values(m.objectReviews??{}).filter(x=>x.mode==="REVIEW").length;
   return n+Object.keys(m.retainedObjects??{}).length;
  },0);
  return {stage,...cost,accepted:count,retained,freshObjects,authorReviews,independent,generated,perAccepted:count&&cost.calls>cost.missing?cost.tokens/count:null};
 });
 return {versions,stages,consultations:totals(usage.filter(r=>r.operation==="consultation"))};
}

// Compare observed per-call averages only within a stage, role, operation and model.
// This is an observational comparison, not a second run of the same prompt.
export function measuredTraffic(rows:Usage[]){
 const t={fresh:0,cached:0,output:0,split:0,generated:0,mcp:0,repairs:0,calls:0};
 for(const r of rows){
  t.calls+=r.calls;
  if(r.input!=null&&r.cached!=null&&r.cached>=0&&r.input>=r.cached){
   t.fresh+=r.input-r.cached;t.cached+=r.cached;t.split+=r.calls;
  }
  if(r.output!=null){t.output+=r.output;t.generated+=r.calls;}
  t.mcp+=r.trace?.calls??r.mcpCalls??0;
  if(r.operation==="format.repair")t.repairs+=r.calls;
 }
 return t;
}
export function inferenceReport(usage:Usage[]){
 const rows=usage.filter(r=>r.operation!=="consultation");
 const totals=budgetTotals(rows);
 const counts=rows.reduce((s,r)=>{
  s.calls+=r.calls;
  if(r.trace){
   s.covered+=r.calls;
   for(const k of ["reads","repeats","omittedBytes","batches","writes","earlierPages"] as const)s[k]+=r.trace[k];
  }
  return s;
 },{calls:0,covered:0,reads:0,repeats:0,omittedBytes:0,batches:0,writes:0,earlierPages:0});
 type Sample={taskKey?:string|null;stage:string;role:string;operation:string;model:string;epoch:string;strategy:string;traced:boolean;tokens:number;calls:number};
 const groups=new Map<string,Map<string,Sample>>();
 for(const r of rows){
  if(!r.epoch||!r.strategy||!r.model||!r.calls||r.input==null||r.output==null)continue;
  const key=JSON.stringify([r.stage,r.role,r.operation,r.model,r.taskKey]);
  let samples=groups.get(key);
  if(!samples){samples=new Map();groups.set(key,samples);}
  const version=JSON.stringify([r.epoch,r.strategy,!!r.trace]);
  const s=samples.get(version)??{taskKey:r.taskKey,stage:r.stage,role:r.role,operation:r.operation,model:r.model,
   epoch:r.epoch,strategy:r.strategy,traced:!!r.trace,tokens:0,calls:0};
  s.tokens+=r.input+r.output;s.calls+=r.calls;
  samples.set(version,s);
 }
 const comparisons=[...groups.values()].flatMap(group=>{
  const samples=[...group.values()];
  return samples.slice(1).map((after,i)=>{
   const before=samples[i],a=before.tokens/before.calls,b=after.tokens/after.calls;
   return {before,after,change:a?(b/a-1)*100:null};
  });
 });
 return {...counts,measured:counts.calls-totals.unknown,tokens:totals.total,comparisons,rows};
}

export function epochLabel(epoch:string){
 const start=epoch.split("|")[0];
 const date=start==="initial"?"Старт":isNaN(Date.parse(start))?start:new Date(start).toLocaleString("ru-RU");
 return date+(epoch.endsWith("|objects-v2")?" · ревью v2":"");
}

export function costGroups(rows:Usage[],byTask=false){
 const groups=new Map<string,Usage[]>();
 for(const r of rows){
  if(byTask&&!r.taskKey?.trim())continue;
  const key=JSON.stringify([r.stage,r.role,...(byTask?[r.taskKey]:[r.operation,r.model,r.strategy])]);
  const items=groups.get(key)??[];
  items.push(r);groups.set(key,items);
 }
 return [...groups].map(([key,items])=>{
  const traffic=measuredTraffic(items);
  const known=items.filter(x=>x.input!=null&&x.output!=null&&!x.unconfirmed);
  const measured=known.reduce((n,x)=>n+x.calls,0);
  const tokens=known.reduce((n,x)=>n+x.input!+x.output!,0);
  return {key,first:items[0],items,...traffic,measured,tokens,average:measured?tokens/measured:null};
 }).filter(g=>!byTask||g.calls>1).sort((a,b)=>b.tokens-a.tokens);
}

export const componentLabels={freshBudget:"Новый вход",cacheBudget:"Вход из кеша",outputBudget:"Выход"};
const budgetLabels={operationBudget:"Задание со всеми попытками",stageBudget:"Текущий этап",storyBudget:"Весь запуск",...componentLabels};
export function resumeBudgets(rows:Usage[],taskKey:string|undefined,stage:string|undefined,settings:Record<string,unknown>){
 return (Object.keys(budgetLabels) as (keyof typeof budgetLabels)[]).map(key=>{
  const byTask=key!=="stageBudget"&&key!=="storyBudget";
  const available=byTask?!!taskKey:key==="stageBudget"?!!stage:true;
  const scoped=rows.filter(r=>byTask?!!taskKey&&r.taskKey===taskKey:key==="stageBudget"?r.stage===stage:true);
  let total=0,unknown=0;
  for(const row of scoped){
   const {input,output,cached}=row;
   const value=key==="outputBudget"?output:key==="freshBudget"||key==="cacheBudget"?
    input==null||cached==null||cached<0||cached>input?null:key==="cacheBudget"?cached:input-cached:
    input==null||output==null?null:input+output;
   if(value==null)unknown+=row.calls;else total+=value;
  }
  const limit=Number(settings[key]??0);
  const costs=(settings.dispatchReserve||settings.stageReserves)&&taskKey?rows.filter(r=>r.taskKey===taskKey&&r.input!=null&&r.output!=null&&r.calls>0)
   .map(r=>Math.ceil((r.input!+r.output!)/r.calls)).sort((a,b)=>a-b):[];
  const protectedTokens=key==="storyBudget"&&settings.stageReserves?String(settings.stageReserves).split(",").reduce((sum,pair)=>{
   const [owner,amount]=pair.split("=");
   if(owner===stage)return sum;
   const spent=rows.filter(r=>r.stage===owner).reduce((n,r)=>n+(r.input??0)+(r.output??0),0);
   return sum+Math.max(0,Number(amount)-spent);
  },0):0;
  const reserve=Object.hasOwn(componentLabels,key)?0:Math.max(Number(settings.dispatchReserve??(settings.stageReserves?1:0)),costs[Math.ceil(costs.length*.9)-1]??0)+protectedTokens;
  const blocked=available&&limit>0&&(unknown>0||total+Math.max(1,reserve)>limit);
  const suggested=blocked&&!unknown?[50000,100000,250000,500000,1000000,2000000,5000000,10000000,25000000,50000000,100000000,250000000,500000000,999999999].find(n=>n>=total+Math.max(1,reserve)):undefined;
  return {key,label:budgetLabels[key],available,total,unknown,limit,blocked,suggested,reserve};
 }).filter(r=>!Object.hasOwn(componentLabels,r.key)||r.limit>0);
}

export function memorySaveError(code:string){
 const messages:Record<string,string>={
  "operation-token-limit":"Проверьте лимит на задание и отдельные лимиты нового входа, кеша и выхода. Обновите показания запуска.",
  "stage-token-limit":"Увеличьте лимит на каждый этап выше расхода текущего этапа.",
  "story-token-limit":"Увеличьте лимит на весь запуск выше его текущего расхода.",
  "missing-token-usage":"Есть вызовы без замера. Увеличение числа не поможет. Проверьте лимиты с неполными показаниями.",
  "bpmn-benchmark-no-match":"В паспорте проекта нет подходящей версии модели по результатам испытаний. Проверьте SHA, профиль, ресурсы и совместимость с MCP. Настройки не изменены.",
  "bpmn-draft-binding-changed":"При сохранении изменился черновик. Транзакция отменена. Обновите запуск и проверьте порции.",
  "bpmn-memory-checkpoint-changed":"Состояние запуска изменилось. Обновите запуск и повторите изменение.",
  "bpmn-assembly-active":"У задания есть черновик. Оставьте прежний формат сборки и версию модели.",
  "bpmn-unresolved-work":"Есть выполняющееся задание или неподтверждённый вызов. Сначала проверьте его состояние.",
  "consultation-busy":"Дождитесь окончания консультации.",
  "bpmn-memory-policy":"Сервер отклонил сочетание настроек памяти. Проверьте режим и значения полей."
 };
 return Object.hasOwn(messages,code)?messages[code]:undefined;
}
