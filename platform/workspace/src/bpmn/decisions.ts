import {profile} from "./process-insights.ts";
import type {Route,RouteStep,Usage,Work} from "./runtime-api.ts";
export const fields=["stage","risk","change","phase","generation","review","reuse","check","method"] as const;
export type Field=typeof fields[number];
export type Rule=Record<Field|"id",string>;
export type Facts=Pick<Rule,"stage"|"risk"|"change"|"phase">;
export type Choice={matches?:string[];hitPolicy?:string;version:number;digest:string;facts:Facts;rule:Rule;controls:string[];steps:string[]};
export const labels:Record<string,string>={
 TYPED:"Формат объектов",REFERENCES:"Однозначность ссылок",FILE_BINDINGS:"Привязка файлов",AUDIT:"Шесть структурных проверок",TRACE_GATE:"Блокировать разрыв связей",FAILURE_GATE:"Требовать негативные автотесты",
 COMPILE_TESTS:"Сборка проверок по сценариям",CONTRACT_MATRIX:"Матрица контрактов",
 "*":"Любое",STANDARD:"Обычный",MEDIUM:"Средний",HIGH:"Высокий",JAVA:"Java",TEST:"Тесты",UI:"Интерфейс",API:"API",OPS:"Поставка",DOCUMENT:"Документ",MIXED:"Смешанные",
 CREATE:"Подготовка",REWORK:"Доработка",REVIEW:"Ревью",AUTO:"Автовыбор",EXPERT:"Нужен эксперт",SAFE:"По совпадению",FRESH:"Заново",BASE:"Базовый",TRACE:"Связи",FAILURE:"Отказы",COMPATIBILITY:"Совместимость",NONE:"По навыкам",
 SLICE:"Декомпозиция",CONTEXT:"Контекст",BUILD:"Разработка",TRIAGE:"Разбор замечаний",
 SCHEMA:"Структура",GRAPH:"Граф",ARCH_MODEL:"Модель архитектуры",OPENAPI:"OpenAPI · Spectral",JAVA_IF_PRESENT:"Java · PMD и Checkstyle при наличии файлов",TEST_LINKS:"Связи с тестами",SHELL_IF_PRESENT:"ShellCheck для скриптов",EVIDENCE:"Свидетельства",
 INPUT:"Входы",REUSE_IF_BOUND:"Сверка с прошлым заключением",DERIVE_IF_PROVEN:"Генерация при достаточных данных",NORMALIZE_IF_SAFE:"Проверка локального исправления",AUTHOR_IF_NEEDED:"Автор при необходимости",PATCH_IF_NEEDED:"Правка при необходимости",VERIFY:"Контроль",
 BMAD_SLICE:"BMAD · Декомпозиция",BMAD_CONTEXT:"BMAD · Контекст",BMAD_BUILD:"BMAD · Разработка",BMAD_TRIAGE:"BMAD · Разбор замечаний"
};
import {methodLibrary} from "./method-library.ts";
export const methods:Record<string,string>=Object.fromEntries(Object.entries(methodLibrary).map(([stage,m])=>[stage,m.key]));
for(const m of Object.values(methodLibrary)){labels[m.key]=m.name;labels["BMAD_"+m.key]??="Методика команды · "+m.name;}
export const delegates:Record<string,string[]>={code:["architect","qa"],api:["lead"],architecture:["developer"],"automated-tests":["developer"],deployment:["architect"]};
export const risks=["STANDARD","MEDIUM","HIGH"],changes=["DOCUMENT","API","JAVA","UI","TEST","OPS","MIXED"],phases=["CREATE","REWORK","REVIEW"];
export const empty=(stage:string,id:string):Rule=>({id,stage,risk:"*",change:"*",phase:"*",generation:"AUTO",review:"AUTO",reuse:"SAFE",check:"BASE",method:"NONE"});
export function options(r:Rule,stages:string[]):Record<Field,string[]>{
 const author=r.phase!=="REVIEW",review=r.phase==="REVIEW"||r.phase==="*";
 return {stage:["*",...stages],risk:["*",...risks],change:["*",...changes],phase:["*",...phases],
  generation:author?["AUTO","EXPERT"]:["AUTO"],review:review?["AUTO","EXPERT",...(r.phase==="REVIEW"?delegates[r.stage]??[]:[])]:["AUTO"],
  reuse:review?["SAFE","FRESH"]:["SAFE"],check:["BASE","AUDIT","TRACE","FAILURE","COMPATIBILITY",...(r.phase==="REVIEW"&&r.review==="AUTO"?["TRACE_GATE",...(r.stage==="automated-tests"?["FAILURE_GATE"]:[])]:[])],
  method:["NONE",...(r.phase==="CREATE"&&methods[r.stage]?[methods[r.stage]]:[])]};
}
export function validField(k:Field,s:string,allowed:string[]){
 if(allowed.includes(s))return true;
 const values=s.split(",");
 return ["risk","change"].includes(k)&&values.length===new Set(values).size&&values.every(v=>v!=="*"&&allowed.includes(v));
}
export function normalize(r:Rule,stages:string[]){
 const allowed=options(r,stages);
 for(const key of fields)if(!validField(key,r[key],allowed[key]))r={...r,[key]:allowed[key][0]};
 return r;
}
export const policies=["FIRST","UNIQUE","PRIORITY","COLLECT"];
export function issue(rows:Rule[],stages:string[],policy="FIRST"){
 if(!policies.includes(policy))return "Неизвестный режим DMN";
 if(rows.length>128)return "В таблице допускается до 128 строк.";
 const ids=new Set<string>();
 for(const [i,r] of rows.entries()){
  if(!/^[A-Za-z][A-Za-z0-9_-]{0,47}$/.test(r.id)||ids.has(r.id)||r.id==="default")return "Проверьте код правила в строке "+(i+1);
  ids.add(r.id);
  const domain=options(r,stages);
  if(fields.some(k=>!validField(k,r[k],domain[k])))return "Недопустимое значение в правиле "+r.id;
  const earlier=rows.slice(0,i).find(p=>(["stage","phase","risk","change"] as const).every(k=>p[k]==="*"||r[k]===p[k]));
  if(earlier&&policy==="FIRST")return "Правило "+earlier.id+" полностью перекрывает "+r.id;
 }
 return "";
}
export function choice(w:Work):Choice|undefined{
 const m=w.result._sdd as {decision?:Choice;inference?:{decision?:Choice}}|undefined;
 return m?.decision??m?.inference?.decision;
}
export function phase(op:string){
 if(op==="agent.execute")return "CREATE";
 if(["agent.rework","collective.integrate"].includes(op))return "REWORK";
 if(op==="collective.review")return "REVIEW";
 return "";
}
export type Scenario="pass"|"repair"|"fail"|"budget"|"timeout"|"length"|"reject";
export type Path={tasks:RouteStep[];branches:string[];stop:string;finished:boolean};
export function walk(route:Route,scenario:Scenario,at:string,start?:string,rounds=1):Path{
 const byId=new Map(route.steps.map(s=>[s.id,s])),seen=new Map<string,number>(),tasks:RouteStep[]=[],branches:string[]=[];
 const outgoing=new Map<string,Route["edges"]>();
 for(const e of route.edges){const list=outgoing.get(e.from)??[];list.push(e);outgoing.set(e.from,list);}
 let node=start?byId.get(start):route.steps.find(s=>s.kind==="START"),stage="",fired=false,repairs=0;
 const stop=(reason:string,finished=false)=>({tasks,branches,stop:reason,finished});
 while(node){
  const count=seen.get(node.id)??0;
  if(count>=32||tasks.length>4096)return stop("Остановлено на цикле "+node.name);
  seen.set(node.id,count+1);
  if(node.artifactType)stage=node.artifactType;
  if(node.operation)tasks.push(node);
  if(stage===at&&scenario==="reject"&&node.kind==="HUMAN")return stop("Отклонено человеком");
  if(stage===at&&node.kind==="AGENT"&&["timeout","length","budget"].includes(scenario))return stop(scenario==="timeout"?"Тайм-аут":scenario==="budget"?"Пауза по бюджету":"Превышен размер ответа");
  if(fired&&scenario==="fail"&&node.kind==="HUMAN")return stop("Проверка отклонена · требуется решение человека");
  const next=outgoing.get(node.id)??[];
  if(!next.length){
   if(fired&&scenario==="fail")return stop("Остановка после отказа проверки");
   if(node.kind!=="END")return stop("Нет продолжения после "+node.name);
   if(scenario!=="pass"&&!fired)return stop("Выбранная ветка недоступна на этом маршруте");
   return stop(node.name||"Конец",!fired||scenario!=="fail");
  }
  // Deployed AND gateways are transit nodes with unconditional edges. Only
  // collapse the exact single-task regions accepted by the execution compiler.
  if(node.kind==="TRANSIT"&&next.length>1&&next.every(e=>!e.condition)){
   const peers=next.map(e=>byId.get(e.to));
   const arrivals=next.map(e=>outgoing.get(e.to)??[]);
   const join=byId.get(arrivals[0][0]?.to);
   if(peers.length>4||new Set(peers).size!==peers.length||peers.some(s=>s?.kind!=="SERVICE")||
      !join||join.kind!=="TRANSIT"||arrivals.some(a=>a.length!==1||a[0].to!==join.id||a[0].condition)||
      route.edges.filter(e=>e.to===join.id).length!==peers.length)
     return stop("Требуется проверка параллельного маршрута");
   const tasksInBlock=peers.filter((s):s is RouteStep=>!!s);
   tasks.push(...tasksInBlock);
   branches.push("Параллельно · "+tasksInBlock.map(s=>s.name).join(" и "));
   node=join;continue;
  }
  let edge=next[0];
  if(next.length>1){
   const code=(e:typeof edge)=>({"Согласовано":"APPROVE","На доработку":"REWORK","Проверка успешна":"PASS","Проверка не пройдена":"FAIL","Готовность подтверждена":"READY"}[e.condition]??e.condition);
   const find=(s:string)=>next.find(e=>code(e)===s);
   const here=(!fired||scenario==="repair"&&repairs<rounds)&&(stage===at||at==="*");
   const def=next.find(e=>["","Иначе","DEFAULT"].includes(e.condition));
   let take:typeof edge|undefined;
   if(here&&scenario==="fail"&&find("PASS")){take=find("FAIL")??def;fired=true;}
   else if(here&&scenario==="repair"&&find("INTEGRATE")){take=find("INTEGRATE");fired=true;repairs++;}
   else if(here&&scenario==="repair"&&find("REWORK")&&!find("HUMAN")){take=find("REWORK");fired=true;repairs++;}
   else if(find("COMPLETE")){
    const votes=next.filter(e=>e!==def&&code(e)!=="COMPLETE");
    take=votes[count]??find("COMPLETE");
   }else take=find("PASS")??find("REVIEW")??find("HUMAN")??find("APPROVE")??find("READY")??find("FINAL");
   if(!take)return stop("Требуется выбор перехода · "+node.name);
   edge=take;branches.push(node.name+" → "+(edge.condition||"Иначе"));
  }
  node=byId.get(edge.to);
 }
 return stop("Вход в процесс не найден");
}
export function estimates(tasks:RouteStep[],choices:Choice[],usage:Usage[],focused:boolean,perCall:number,batches:number,first?:{choices:Choice[];pages:number;filled:number;total:number}){

 const result=tasks.map((task,i)=>{
  const selected=(i===0&&first?first.choices:choices).find(c=>c.facts.stage===task.artifactType&&c.facts.phase===phase(task.operation));
  const rule=selected?.rule;
  const agent=task.kind==="AGENT",human=task.kind==="HUMAN";
  const report=focused&&task.operation==="collective.review"&&["quality-review","developer-review","architecture-review","pr-review","release-review"].includes(task.artifactType)&&
   rule?.review==="AUTO"&&!["TRACE","FAILURE","COMPATIBILITY"].includes(rule.check)&&rule.reuse==="SAFE";
  const auto=focused&&task.operation==="agent.execute"&&["quality-review","automated-tests","contract-tests"].includes(task.artifactType)&&
   rule?.generation==="AUTO"&&["BASE","AUDIT"].includes(rule.check)&&selected?.facts.risk!=="HIGH";
  const reuse=task.operation==="collective.review"&&rule?.reuse==="SAFE"&&rule.review==="AUTO"&&rule.check==="BASE";
  const may=agent&&!report;
  const {observed,median,p90,calls90,missing}=profile(usage,task,perCall);
  const resumed=i===0&&first&&first.total>0;
  const low=may&&(resumed||!auto&&!reuse&&(task.operation!=="collective.integrate"||rule?.generation==="EXPERT"))?1:0;
  const high=may?Math.max(batches,calls90):0;
  return {task,selected,human,low,high,unit:p90,median,observed,missing,
   reason:resumed?"Продолжение · порций "+first.pages+" · собрано "+first.filled+" из "+first.total:human?"Решение человека":report?"Сверка квитанции и PR":!agent?"Сервис":auto?"Генерация при достаточных данных":reuse?"Повторное использование при совпадении":task.operation==="collective.integrate"?"Возможна локальная правка":"Эксперт"};
 });
 return {result,low:result.reduce((a,t)=>a+t.low,0),high:result.reduce((a,t)=>a+t.high,0),human:result.filter(t=>t.human).length,
  min:result.reduce((a,t)=>a+t.low*t.median,0),max:result.reduce((a,t)=>a+t.high*t.unit,0)};
}

export function scenarioFile(raw:string,stages:string[]){
 const data=JSON.parse(raw);
 if(!data||typeof data.title!=="string"||!data.title.trim()||data.title.length>200||!Array.isArray(data.stages)||!data.stages.length||data.stages.length>stages.length)throw Error("Проверьте название и список этапов");
 const overrides=new Map<string,{risk:string;change:string}>();
 for(const item of data.stages){
  if(!item||!stages.includes(item.stage)||overrides.has(item.stage)||!risks.includes(item.risk)||!changes.includes(item.change))throw Error("Проверьте этапы, риск и вид изменений");
  overrides.set(item.stage,{risk:item.risk,change:item.change});
 }
 return {title:String(data.title),overrides};
}
