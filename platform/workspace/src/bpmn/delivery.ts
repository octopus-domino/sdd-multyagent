import {projectGraph,type Vertex} from "./project-graph.ts";
import {decode} from "./formal.ts";
import type {Detail,Usage,Work} from "./runtime-api.ts";
export const revision="466d3822ba28eeff215d08a52500b2aa4df06cf3";
export const recipes=[
  {
    "file": "skills/method/bmad-agent-po/references/slice.md",
    "sha": "0558688cba8ee776202e35c6f0811a947ceac758a3a796e621cf516613ac38a4",
    "role": "lead",
    "stage": "implementation-plan",
    "name": "BMAD 466d382 · Вертикальная декомпозиция",
    "instruction": "Выдели минимальный самостоятельно проверяемый результат пользователя. Сопоставь цель, реализацию и приёмку. Выдели общие зависимости один раз."
  },
  {
    "file": "skills/method/bmad-project-context/references/template.md",
    "sha": "5e2bc291e734a481fd2925877adfbe82b03313f300baf67dfdb6fa22a1181601",
    "role": "architect",
    "stage": "architecture",
    "name": "BMAD 466d382 · Контекст проекта",
    "instruction": "Зафиксируй только влияющие на решение ограничения проекта, границы ответственности и проверяемые исключения. Ссылайся на уже принятые правила."
  },
  {
    "file": "skills/method/bmad-build/step-03-implement.md",
    "sha": "90d51381abaf357b712eb360f8149c92125734ea113888dfbc8237bfd348d806",
    "role": "developer",
    "stage": "code",
    "name": "BMAD 466d382 · Разработка с проверками",
    "instruction": "Для каждого изменённого поведения проверь положительный и отрицательный примеры. Используй UNIT/1 в пределах контракта этапа. До получения квитанции указывай, что выполнение не подтверждено."
  },
  {
    "file": "skills/method/bmad-code-review/step-03-triage.md",
    "sha": "950b8c0faa9ede279a16aa5c741f903792b849836413ac7ee79a4b57503e29cf",
    "role": "developer",
    "stage": "developer-review",
    "name": "BMAD 466d382 · Разбор замечаний",
    "instruction": "Проверь воспроизводимость на проверяемом коммите. Сгруппируй одинаковые исправления, сохрани все исходные ID, различай дефект, вопрос и улучшение."
  }
];
export async function adapt(role:string,text:string){
 if(text.length>64000)throw Error();
 const bytes=new TextEncoder().encode(text.replaceAll("\r\n","\n"));
 const hash=Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256",bytes)),n=>n.toString(16).padStart(2,"0")).join("");
 const item=recipes.find(s=>s.role===role&&s.sha===hash);
 if(!item)throw Error();
 return {role,stage:item.stage,name:item.name,instruction:item.instruction,enabled:false};
}
type Audit={model?:{digest:string;typed:number;legacy:number;blocked:number;executed:number;reused:number;waves:number;width:number;blockedIds:string[];recomputed:string[]};objects:number;edges:number;files:number;javaFiles:number;tests:number;unresolved:number;duplicateIds:number;unboundFiles:number;cycles:number;findings:Record<string,number>;examples:string[]};
type Meta={engineering?:Audit;codeSha256?:string;testsSha256?:string;planSha256?:string;commitSha?:string;caseExecution?:Record<string,string>;
 receipt?:{coverage?:Record<string,number>;status:string;receiptId:string;runId:string;commitSha:string};rootCauses?:{severity:string;ids:string[]}[];
 inference?:{mode?:string;modelCalled?:boolean;context?:{engineeringMode?:string;delivery?:{mode:string;risk:string;reasons:string[];lens:string;matrixSha256:string;obligations?:Record<string,string>;practiceVersion:number}}}};
export const meta=(w?:Work)=>(w?.result._sdd??{}) as Meta;
const accepted=(v:Vertex)=>["ACCEPTED","PUBLISHED"].includes(v.view.status);
export function coverage(d:Detail,g=projectGraph(d)){
 const plan=g.latest.get("test-plan"),tests=g.latest.get("automated-tests");
 const commit=d.work.filter(w=>w.operation==="git.commit"&&w.state==="COMPLETE").at(-1);
 const sha=typeof commit?.result.headSha==="string"?commit.result.headSha:undefined;
 const pr=d.work.filter(w=>w.operation==="git.pr.upsert"&&w.state==="COMPLETE").at(-1);
 const last=d.work.filter(w=>w.operation==="sandbox.test"&&w.state==="COMPLETE").at(-1);
 const m=meta(last),r=m.receipt;
 const code=g.latest.get("code");
 const bound=!!(code&&["ACCEPTED","PUBLISHED"].includes(code.view.status)&&
   meta(commit).codeSha256===code.view.revision.sha256&&m.codeSha256===code.view.revision.sha256&&
   sha&&/^[a-f0-9]{40}$/.test(sha)&&m.commitSha===sha&&r?.commitSha===sha&&r.runId===d.instance.id&&
   r.receiptId&&r.receiptId===last?.result.receipt&&r.status===last?.result.verdict&&
   commit&&last&&d.work.indexOf(commit)<d.work.indexOf(last)&&meta(commit).testsSha256===m.testsSha256&&
   (!pr||d.work.indexOf(pr)<d.work.indexOf(commit)||pr.result.headSha===sha)&&
   tests&&plan&&["ACCEPTED","PUBLISHED"].includes(tests.view.status)&&
   ["ACCEPTED","PUBLISHED"].includes(plan.view.status)&&m.testsSha256===tests.view.revision.sha256&&m.planSha256===plan.view.revision.sha256);
 const rows=(plan?.items??[]).filter(v=>v.node.kind==="SCENARIO").map(v=>{
   const upstream=g.walk([v.key],false).map(t=>t.item);
   const roots=upstream.filter(i=>i.node.kind==="REQUIREMENT");
   const tasks=new Set(roots.flatMap(i=>(g.incoming.get(i.key)??[]).filter(x=>x.node.kind==="TASK"&&g.active.has(x.key)).map(x=>x.node.title)));
   const files=(g.incoming.get(v.key)??[]).filter(x=>x.node.kind==="AUTOTEST"&&tests?.items.includes(x)&&x.node.file&&
      Object.hasOwn(tests.doc?.files??{},x.node.file)&&!(/^SCN_(WEB|E2E)_/.test(v.node.id)&&x.node.id.startsWith("DEV_TEST_")));
   const stale=upstream.some(i=>!g.active.has(i.key)||g.broken.has(i.key)||!accepted(i))||files.some(i=>!accepted(i)||g.broken.has(i.key));
   const observed=bound&&!stale&&files.length?m.caseExecution?.[v.node.id]:undefined;
   const status=!files.length?"Нет теста":stale?"Сверить редакции":observed==="FAIL"?"Ошибка":observed==="SKIP"?"Пропущен":
    observed==="PASS"&&r?.status==="PASS"?"Выполнен":"Нет подтверждения";
   return {id:v.node.id,title:v.node.title,expected:decode(v.node.kind,v.node.statement)?.then??v.node.statement,
    requirements:roots.map(x=>x.node.title),tasks:[...tasks],criteria:upstream.filter(i=>i.node.kind==="CRITERION").map(x=>x.node.title),
    files:files.map(x=>x.node.file!),status};
 });
 const missing=g.current.filter(v=>["REQUIREMENT","CRITERION"].includes(v.node.kind)&&
  !g.walk([v.key],true).some(t=>t.item.node.kind==="SCENARIO"&&plan?.items.includes(t.item))).map(v=>v.node.title);
 const current=bound&&code&&tests&&plan&&[code,tests,plan].every(x=>["ACCEPTED","PUBLISHED"].includes(x.view.status))
   &&meta(commit).codeSha256===code.view.revision.sha256&&r?.status==="PASS";
 const counters=current?r?.coverage:undefined;
 const labels={LINE:"Строки",BRANCH:"Ветви",METHOD:"Методы",INSTRUCTION:"Инструкции"};
 const measures=Object.entries(labels).flatMap(([key,label])=>{
   const hit=counters?.[key+"_COVERED"],miss=counters?.[key+"_MISSED"];
   if(hit===undefined||miss===undefined||![hit,miss].every(n=>Number.isSafeInteger(n)&&n>=0&&n<1e9)||hit+miss===0)return [];
   return [{label,hit,total:hit+miss}];
 });
 const audits=Array.from(g.latest.entries()).flatMap(([stage,a])=>{
   const w=d.work.find(x=>x.taskId===a.view.revision.sourceTaskId&&x.state==="COMPLETE");
   const audit=meta(w).engineering;
   return audit?[{stage,version:a.view.revision.version,audit,mode:meta(w).inference?.context?.engineeringMode}]:[];
 });
 return {rows,missing,measures,audits,sha:bound?sha:undefined,plan:plan?.view.revision.sha256,receipt:bound?r?.receiptId:undefined};
}
export function routes(rows:Usage[]){
 const groups=new Map<string,{stage:string;role:string;reason:string;strategy:string;model:string;operation:string;calls:number;tokens:number;unknown:number;failures:number}>();
 for(const row of rows){
   const {stage,role,operation}=row,reason=row.dispatchReason||"Нет детализации",strategy=row.strategy||"—",model=row.model||"—";
   const key=JSON.stringify([stage,role,operation,model,strategy,reason]);
   const g=groups.get(key)??{stage,role,operation,reason,strategy,model,calls:0,tokens:0,unknown:0,failures:0};
   g.calls+=row.calls;
   if(row.unconfirmed||row.input==null||row.output==null)g.unknown+=row.calls;else g.tokens+=row.input+row.output;
   if(row.previousFailure)g.failures+=row.calls;
   groups.set(key,g);
 }
 return [...groups.values()].sort((a,b)=>b.tokens-a.tokens);
}
export function problems(d:Detail){
 const rows=new Map<string,{role:string;stage:string;code:string;count:number;action:string}>();
 function add(role:string,stage:string,code:string,count:number){
   const key=JSON.stringify([role,stage,code]),action=/facts|schema|shape|field|format/.test(code)?
    "Проверяй обязательные поля facts по типу объекта перед отправкой. При исправлении сохрани ID и связи.":
    /length|long|token|budget/.test(code)?"Разделяй правки по объектам и используй сохранённые порции. Проверь размер повторно передаваемого контекста.":
    /gateway|http|timeout/.test(code)?"Проверить транспорт и завершение предыдущего вызова. Изменение навыка не требуется.":
    "Воспроизвести на исходной редакции, выделить проверяемое условие и добавить регрессионный пример.";
   const item=rows.get(key)??{role,stage,code,count:0,action};item.count+=count;rows.set(key,item);
 }
 for(const u of d.passport?.usage??[])if(u.previousFailure)add(u.role,u.stage,u.previousFailure,u.calls);
 for(const w of d.work)if(w.failureCode&&w.state!=="COMPLETE"){
   const step=d.route?.steps.find(s=>s.id===w.activityId);
   add(step?.role||w.assignee,step?.artifactType||w.operation,w.failureCode,1);
 }
 return [...rows.values()].sort((a,b)=>b.count-a.count);
}
