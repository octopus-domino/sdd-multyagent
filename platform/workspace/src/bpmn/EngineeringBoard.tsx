import {StageOverview} from "./StageOverview";
import {attachSkill,methodsFor,type Area,type Skill} from "./engineering-center";
import {CapacityPanel} from "./CapacityPanel";
import {useEffect,useState} from "react";
import {ApiFailure,errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import {comparePractice,type Comparison,type Benchmarks,readPractice,savePractice,simulate,type Catalog,type Revision} from "./practice-api";
import {artifactNames,roles,opLabel} from "./RuntimeRoute";
import {mine,controlsDelta,forecast,modelCosts,skillOutcomes} from "./process-insights";
import {rehearse,rehearseDraft,type Rehearsal,instances,publicationSources,monitoringSnapshot,type Detail,type Route,type Instance} from "./runtime-api";
import {policies,scenarioFile,choice,labels,empty,fields,options,normalize,issue,walk,methods,changes,risks,phases,estimates,type Choice,type Rule,type Field,type Scenario} from "./decisions";
import {importCompiled,importTable,exportDMN,expand} from "./dmn";
import {adapt,recipes,revision as bmadVersion} from "./delivery";
import {templates} from "./template-library";
import {methodLibrary} from "./method-library";
import "./decisions.css";

const stages=Object.keys(artifactNames);
const title=(s:string)=>artifactNames[s]??labels[s]??roles[s]??s;
const heading:Record<Field,string>={stage:"Этап BPMN",risk:"Риск",change:"Вход",phase:"Операция",generation:"Автор",review:"Ревью",reuse:"Заключение",check:"Фокус",method:"BMAD"};
const num=(n:number)=>n.toLocaleString("ru-RU");
const focus="SDD_Pilot_Focused_Overview";
function problem(e:unknown){
 if(e instanceof ApiFailure){
  if(e.code==="bpmn-rehearsal-busy")return "Другой расчёт Flowable ещё выполняется.";
  if(e.code==="bpmn-decision-conflict")return "Совпадающие правила конфликтуют. Уточните условия или назначения.";
  if(e.code==="bpmn-decision-shadowed")return "Предыдущие строки полностью перекрывают одно из правил. Измените порядок.";
  if(e.code==="bpmn-admission-blocked")return "Пакет не прошёл проверку допуска. Откройте замечания к схеме.";
  if(e.status===409)return "Версия уже изменилась. Выгрузите свою таблицу и обновите страницу.";
  if(e.code==="bpmn-benchmark-invalid")return "Проверьте контрольные суммы, роли, показатели и допустимые ресурсы сравнительных прогонов.";
  if(e.code==="bpmn-decision-invalid")return "Проверьте значения и допустимые роли в таблице решений.";
  return errorText(e);
 }
 return e instanceof Error?e.message:"Не удалось выполнить операцию";
}
function select(name:string,value:string,values:string[],onChange:(s:string)=>void){
 return <select aria-label={name} title={name} value={value} onChange={e=>onChange(e.target.value)}>{values.map(v=><option key={v} value={v}>{title(v)}</option>)}</select>;
}
function download(rows:Rule[],policy:string){
 const a=document.createElement("a");
 a.href=URL.createObjectURL(new Blob([exportDMN(rows,policy)],{type:"application/xml"}));a.download="sdd-engineering.dmn";a.click();
 setTimeout(()=>URL.revokeObjectURL(a.href),1000);
}
type Preview={route:Route;focused:boolean;name:string;saved?:{root:string;versions:Record<string,number>}};
export type BoardProps={routeRevision?:string;canManageSkills?:boolean;c:AuthoringConnection;detail?:Detail;stage?:string;draft?:()=>Promise<Preview>};
export function Decisions(props:BoardProps){
 const [open,set]=useState(false);
 return <details className="panel decisions" onToggle={e=>{if(e.currentTarget.open)set(true);}}>
  <summary>Инженерные проверки · DMN, BMAD и симулятор</summary>
  {open&&<Board {...props}/>}
 </details>;
}
export function Board({c,detail,stage,draft,routeRevision,area,run:runId,pickRun,navigate,onDirty,onBusy,canManageSkills}:BoardProps&{
 area?:Area|"Этапы SDLC";run?:string;pickRun?:(id:string)=>void;navigate?:(area:Area)=>void;onDirty?:(dirty:boolean)=>void;onBusy?:(busy:boolean)=>void;
}){
 const [skills,setSkills]=useState<Skill[]>([]);
 const [retry,again]=useState(0);
 const [revision,setRev]=useState<Revision>(),[base,setBase]=useState<Revision>(),[rows,setRows]=useState<Rule[]>([]);
 const [internal,sectionOf]=useState(detail?"Симулятор":"Правила");
 const section=area==="DMN"?internal:area??internal;
 const [catalog,setCatalog]=useState<Catalog>();
 const [floors,setFloors]=useState<Record<string,string>>({});
 const [benchmarks,setBenchmarks]=useState<Benchmarks>({});
 const [routes,setRoutes]=useState<Record<string,string>>({});
 const [policy,setPolicy]=useState("FIRST");
 const [matrix,setMatrix]=useState<{key:string;value:Comparison}>();
 const [filter,filterMatrix]=useState("");
 const [notice,tell]=useState(""),[error,fail]=useState(""),[busy,wait]=useState(false);
 const [selected,choose]=useState(stage&&stages.includes(stage)?stage:"code");
 useEffect(()=>{if(stage&&stages.includes(stage))choose(stage);show(undefined);},[stage,detail?.instance.id,detail?.instance.updatedAt]);
 useEffect(()=>show(undefined),[routeRevision]);
 const [story,setStory]=useState<ReturnType<typeof scenarioFile>>();
 const [risk,setRisk]=useState("STANDARD"),[change,setChange]=useState("DOCUMENT"),[scenario,setScenario]=useState<Scenario>("pass");
 const [rounds,setRounds]=useState(1);
 const [result,show]=useState<{native?:Rehearsal;pinned?:Choice[];before:Choice[];after:Choice[];route:Route;focused:boolean;name:string}>();
 const [cost,price]=useState(10000),[batches,count]=useState(3),[history,setHistory]=useState<Instance[]>([]),[other,compare]=useState<Detail>();
 const [remaining,limit]=useState(!!detail?.work.some(w=>["PENDING","UNKNOWN","CLAIMED"].includes(w.state)));
 const [project,setProject]=useState("");
 const [version,versionOf]=useState(0);
 useEffect(()=>{
  const ctrl=new AbortController();
  void readPractice(c.token,c.team.id,-1,ctrl.signal).then(async index=>{
   const live=detail?.practiceVersion??index.latest;
   const pinned=live===index.latest?index.revision:(await readPractice(c.token,c.team.id,live,ctrl.signal)).revision;
   if(!ctrl.signal.aborted){show(undefined);setCatalog(index.catalog);setFloors(index.revision.document.riskFloors??{});setRoutes(index.revision.document.riskModels??{});setBenchmarks(index.revision.document.benchmarks??{});setPolicy(index.revision.document.hitPolicy??"FIRST");setBase(pinned);setRev(index.revision);setSkills(index.revision.document.skills??[]);setRows(index.revision.document.decisions??[]);versionOf(live);}
  }).catch(e=>{if(!ctrl.signal.aborted)fail(problem(e));});
  return ()=>ctrl.abort();
 },[c.token,c.team.id,detail?.practiceVersion,retry]);
 const dirty=!!revision&&(JSON.stringify(skills)!==JSON.stringify(revision.document.skills??{})||JSON.stringify(benchmarks)!==JSON.stringify(revision.document.benchmarks??{})||JSON.stringify(floors)!==JSON.stringify(revision.document.riskFloors??{})||JSON.stringify(routes)!==JSON.stringify(revision.document.riskModels??{})||policy!==(revision.document.hitPolicy??"FIRST")||JSON.stringify(rows)!==JSON.stringify(revision.document.decisions??[]));
 useEffect(()=>onDirty?.(dirty),[dirty,onDirty]);
 useEffect(()=>onBusy?.(busy),[busy,onBusy]);
 if(!revision||!base)return error?<p role="alert">{error} <button type="button" onClick={()=>{fail("");again(v=>v+1);}}>Повторить загрузку</button></p>:<p role="status">Загрузка версий…</p>;
 const invalid=issue(rows,stages,policy);
 const matrixKey=JSON.stringify([c.team.id,base.version,revision.version,policy,rows,floors,routes,benchmarks,skills]);
 const report=matrix?.key===matrixKey?matrix.value:undefined;
 async function checkMatrix(){
  if(!base||!revision||busy||invalid)return;
  wait(true);fail("");setMatrix(undefined);
  try{
   const value=await comparePractice(c.token,c.team.id,base.document,{...revision.document,skills,decisions:rows,hitPolicy:policy,riskModels:routes,riskFloors:floors,benchmarks});
   setMatrix({key:matrixKey,value});filterMatrix("");
  }catch(e){fail(problem(e));}finally{wait(false);}
 }
 const edit=c.team.editable&&!detail;
 const update=(next:Rule[])=>{setRows(next);show(undefined);tell("");fail("");};
 const move=(i:number,j:number)=>{const copy=[...rows];copy.splice(j,0,...copy.splice(i,1));update(copy);};
 const freshId=()=>{let n=1;while(rows.some(r=>r.id==="R"+n))n++;return "R"+n;};
 const insert=(method=false)=>{
  const rule=empty(selected,freshId());
  if(method){rule.phase="CREATE";rule.method=methods[selected];}
  update([rule,...rows]);
 };
 const save=async()=>{
  if(!edit||busy||invalid||!dirty)return;
  wait(true);fail("");
  try{
   const next=await savePractice(c.token,c.team.id,revision.version,{...revision.document,skills,decisions:rows,hitPolicy:policy,riskModels:routes,riskFloors:floors,benchmarks});
   setRev(next);setSkills(next.document.skills??[]);setRows(next.document.decisions??[]);show(undefined);
   tell("Сохранена версия команды "+next.version+". Действующие запуски сохраняют прежнюю версию до переключения в паспорте.");
  }catch(e){fail(problem(e));}finally{wait(false);}
 };
 const active=remaining?detail?.work.find(w=>["PENDING","UNKNOWN","CLAIMED"].includes(w.state)):undefined;
 const assembly=active&&detail?.agentStatus?.[active.taskId];
 async function run(native=false){
  if(!revision||!base||busy||invalid)return;
  if(remaining&&detail&&!active){fail("Нет текущего задания. Снимите отметку расчёта от текущей задачи.");return;}
  wait(true);fail("");show(undefined);
  try{
   const data:Preview=detail?.route?{route:detail.route,focused:detail.publication.sourceMembers.some(m=>m.key===focus),name:detail.instance.storyTitle??detail.instance.id}:
    draft?await draft():{route:expand(templates.map(t=>({key:t.id,xml:t.xml})),focus).route,focused:true,name:"SDLC v7 · профильное ревью"};
   let bindings=data.route.steps;
   if(detail&&detail.publication.sourceMembers.length){
    const files=await publicationSources(c,detail.publication.id);
    const input=files.map(f=>({key:detail.publication.sourceMembers.find(m=>m.draftId===f.id)?.key??f.templateId??f.id,xml:f.xml}));
    const root=detail.publication.sourceMembers.find(m=>m.draftId===detail.publication.draftId)?.key;
    if(root){
     const expanded=expand(input,root).route;
     bindings=expanded.steps;
     if(expanded.steps.length===data.route.steps.length&&data.route.steps.every(s=>bindings.some(b=>b.id===s.id&&b.operation===s.operation)))data.route=expanded;
    }
   }
   const cases=stages.flatMap(stage=>phases.map(phase=>{
    const author=bindings.find(s=>s.artifactType===stage&&s.operation==="agent.execute") as {method?:string}|undefined;
    return {stage,phase,...(story?.overrides.get(stage)??{risk,change}),method:phase==="CREATE"?author?.method:undefined};
   }));
   const ctrl=new AbortController();
   const [before,after]=await Promise.all([simulate(c.token,c.team.id,base.version,base.document.decisions??[],cases,ctrl.signal,base.document.hitPolicy,base.document.riskFloors),
     simulate(c.token,c.team.id,revision.version+(dirty?1:0),rows,cases,ctrl.signal,policy,floors)]);
   const pin=active&&detail?.draftVersions?.[active.taskId];
   let pinned:Choice[]|undefined;
   if(active&&(pin!=null||assembly?.total||assembly?.parked)){
    const rev=pin==null||pin===base.version?base:(await readPractice(c.token,c.team.id,pin,ctrl.signal)).revision;
    pinned=await simulate(c.token,c.team.id,rev.version,rev.document.decisions??[],cases,ctrl.signal,rev.document.hitPolicy,rev.document.riskFloors);
   }
   if(native&&!detail&&!data.saved)throw Error("Для проверки в Flowable сохраните весь пакет процесса.");
   const trace=native&&detail?await rehearse(c,detail.instance.id,selected,scenario,rounds,remaining):
      native&&data.saved?await rehearseDraft(c,data.saved,selected,scenario,rounds):undefined;
   if(trace&&trace.tasks.some(id=>!data.route.steps.some(s=>s.id===id)))throw Error("Состав задач изменился. Откройте актуальную версию процесса.");
   if(trace&&detail&&trace.sha256!==detail.publication.compiledSha256)throw Error("Публикация изменилась. Обновите запуск.");
   show({...data,before,after,pinned,native:trace});
  }catch(e){fail(problem(e));}finally{wait(false);}
 }
 const trace=result?.native;
 const states:Record<string,string>={END:"Конец процесса",WAIT:"Ожидание",LIMIT:"Достигнут предел симуляции",DIVERGED:"История расходится с маршрутом",HUMAN:"После отказа нужно решение человека",UNREACHED:"Событие недостижимо",FAILED:"Проверка отклонена",REJECT:"Отклонено человеком",TIMEOUT:"Тайм-аут",BUDGET:"Пауза по бюджету",LENGTH:"Превышен размер ответа"};
 const routeIndex=new Map(result?.route.steps.map(s=>[s.id,s]));
 const path=result&&(trace?{tasks:trace.tasks.flatMap(id=>routeIndex.get(id)??[]),stop:states[trace.status]??trace.status,branches:trace.tasks.map(id=>routeIndex.get(id)?.name??id)}
   :walk(result.route,scenario,selected,active?.activityId,rounds));
 const usage=[...(detail?.passport?.usage??[]),...(detail?.instance.id!==other?.instance.id?other?.passport?.usage??[]:[])];
 const plans=result&&path?[result.before,result.after].map(x=>estimates(path.tasks,x,usage,result.focused,cost,batches,result.pinned?{choices:result.pinned,pages:assembly?.pages??0,filled:assembly?.filled??0,total:assembly?.total??0}:undefined)):[];
 const cap=Number(detail?.passport?.policy.storyBudget??0);
 const recorded=detail?.passport?.usage??[];
 const budget=cap>0&&(!active||recorded.every(u=>u.input!=null&&u.output!=null))?
  Math.max(0,cap-(active?recorded.reduce((n,u)=>n+u.input!+u.output!,0):0)):-1;
 const projection=plans[1]&&forecast(plans[1].result,usage,budget);
 const delta=result?controlsDelta(result.before,result.after):[];
 if(area==="Этапы SDLC"&&pickRun&&navigate)return <StageOverview c={c} stage={selected} choose={v=>{choose(v);show(undefined);}}
   draft={draft} routeRevision={routeRevision} run={runId??""} pickRun={pickRun} catalog={catalog} dirty={dirty}
   team={{...revision,document:{...revision.document,decisions:rows,skills,riskFloors:floors,riskModels:routes,benchmarks,hitPolicy:policy}}}
   risk={risk} change={change} setRisk={setRisk} setChange={setChange}
   navigate={a=>{if(a==="DMN")sectionOf("Правила");show(undefined);navigate(a);}}/>;
 const control=catalog?.stages[selected];
 const recipe=recipes.find(r=>r.stage===selected);
 return <>
  <p>{detail?"В запуске закреплена версия "+base.version+". Показана последняя версия команды для сравнения.":edit?"Изменения сохраняются в новой версии команды. Запущенные процессы сохраняют свои настройки.":"Просмотр настроек команды."} Версия команды {revision.version}{dirty?" · черновик":""}.</p>
  <fieldset disabled={busy}>
  <nav className="dm-nav" hidden={!!area&&area!=="DMN"} aria-label="Разделы таблицы решений">{(area?["Правила","Зависимости"]:["Правила","Зависимости","Симулятор","Мониторинг"]).map(k=><button type="button" aria-pressed={section===k} key={k} onClick={()=>sectionOf(k)}>{k}{k==="Правила"&&dirty?" · изменено":""}</button>)}</nav>
  <div className="dm-controls" hidden={section==="BMAD"}><label>Этап {select("Этап",selected,stages,v=>{choose(v);show(undefined);})}</label>
  </div>
  {section==="BMAD"&&<section>
   <h2>Методики по этапам SDLC</h2>
   <p>Методика задаёт способ работы при создании артефакта. Условия её применения задаются в DMN. Назначения в конкретной схеме BPMN проверяйте в симуляторе.</p>
   <p>Версия BMAD · {bmadVersion.slice(0,7)}. Остальные методики разработаны командой. Навык роли включается отдельно.</p>
   <div className="dm-scroll ec-methods"><table><thead><tr><th>Этап и роль</th><th>Методика</th><th>Правила DMN</th><th>Навык роли</th></tr></thead>
    <tbody>{methodsFor(rows,skills).map(({stage,method,recipe,skill,bindings})=><tr key={stage} data-active={stage===selected}>
     <td><strong>{title(stage)}</strong>{title(method.role)}</td>
     <td><strong>{method.name}</strong>{recipe?<a href={"https://github.com/bmad-code-org/BMAD-METHOD/blob/"+bmadVersion+"/"+recipe.file} target="_blank" rel="noreferrer">BMAD · источник</a>:"Методика команды"}
      <p>{recipe?.instruction??method.instruction}</p></td>
     <td>{bindings.length?bindings.map(r=><p key={r.id}>{r.id} · {r.risk==="*"?"Любой риск":r.risk.split(",").map(title).join(", ")}</p>):<p>Нет назначения</p>}
      <button type="button" onClick={()=>{
       choose(stage);sectionOf("Правила");show(undefined);
       if(edit&&!bindings.length){const rule=empty(stage,freshId());rule.phase="CREATE";rule.method=method.key;update([rule,...rows]);}
       navigate?.("DMN");
      }}>{edit&&!bindings.length?"Добавить в черновик DMN":"К правилам"}</button></td>
     <td>{!recipe?"—":skill?<><label><input type="checkbox" checked={skill.enabled} disabled={!edit||!canManageSkills} onChange={e=>{
       setSkills(skills.map(s=>s===skill?{...s,enabled:e.target.checked}:s));tell("");show(undefined);
      }}/> {skill.enabled?"Включён":"Выключен"}</label><details><summary>Инструкция</summary><p>{skill.instruction}</p></details></>:
      edit&&canManageSkills?<label>Добавить из .md<input type="file" accept=".md" aria-label={"Навык BMAD · "+title(stage)} onChange={async e=>{
       const f=e.target.files?.[0];e.target.value="";if(!f)return;
       wait(true);fail("");tell("");
       try{
        if(f.size>64000)throw Error();
        const incoming=await adapt(recipe.role,await f.text());
        if(incoming.stage!==stage)throw Error();
        setSkills(attachSkill(skills,incoming));tell("Проверенный навык добавлен в черновик и выключен.");show(undefined);
       }catch{fail("Проверьте файл закреплённой версии BMAD, соответствие этапу и лимит 64 навыка.");}finally{wait(false);}
      }}/></label>:"Не добавлен"}</td>
    </tr>)}</tbody>
   </table></div>
  </section>}
  <div hidden={section!=="Правила"}><div className="dm-controls">
  {edit&&<button type="button" onClick={()=>insert()}>Добавить правило</button>}
  {edit&&methods[selected]&&<button type="button" onClick={()=>insert(true)}>Добавить методику {recipe?"BMAD":"команды"}</button>}
  <button type="button" disabled={!!invalid} onClick={()=>download(rows,policy)}>Экспорт DMN</button>
  {edit&&<label>Импорт DMN или матрицы KIE в черновик<input type="file" accept=".dmn,.xml,.json" onChange={async e=>{
   const file=e.target.files?.[0];e.target.value="";if(!file)return;
   try{if(file.size>1500000)throw Error("Файл слишком большой");const raw=await file.text();
    const table=file.name.toLowerCase().endsWith(".json")?importCompiled(raw,stages):importTable(raw,stages);
    setPolicy(table.policy);update(table.rows);
    if("sha256" in table)tell("Проверены все 1 008 сочетаний. SHA-256 исходной модели по данным компилятора · "+table.sha256);}catch(e){fail(problem(e));}
  }}/></label>}</div>
  </div>
  <div hidden={section!=="Зависимости"}>
  <details open><summary>Схема зависимостей решений · {title(selected)}</summary>
    <p>Оценку риска можно повысить для выбранного этапа. Профиль модели и каталог операций находятся под схемой.</p>
    <div className="dm-graph">
     <section><b>Входные данные</b><p>{title(selected)}</p>{select("Вид изменений",change,changes,v=>{setChange(v);show(undefined);})}{select("Исходный риск",risk,risks,v=>{setRisk(v);show(undefined);})}</section>
     <section><b>Минимальный риск</b><p>Для входа «{title(change)}»</p>
      <select aria-label="Минимальный риск" disabled={!edit} value={floors[selected+"/"+change]??""} onChange={e=>{
       const next={...floors},key=selected+"/"+change;if(e.target.value)next[key]=e.target.value;else delete next[key];setFloors(next);show(undefined);
      }}><option value="">По анализу</option><option value="MEDIUM">Средний</option><option value="HIGH">Высокий</option></select>
      <small>Повышает исходную оценку. Понижение запрещено.</small></section>
     <section><b>Решения · {policy}</b>{result?result.after.filter(v=>v.facts.stage===selected).map(v=><p key={v.facts.phase}>{title(v.facts.phase)} · {title(v.facts.risk)} · {v.matches?.join(", ")||"базовое"}</p>):<p>Запустите расчёт для выбранных входов.</p>}</section>
     <section><b>Исполнение</b>{result?.after.filter(v=>v.facts.stage===selected).map(v=><p key={v.facts.phase}>{title(v.facts.phase)} · {title(v.facts.phase==="REVIEW"?v.rule.review:v.rule.generation)} · {title(v.rule.check)} · {title(routes[selected+"/"+v.facts.risk]??"по исполнителю")}</p>)}</section>
    </div>
    <button type="button" disabled={!!invalid} onClick={()=>void run()}>Рассчитать решения</button>
  </details>
  <details><summary>Выбор модели по результатам испытаний</summary>
   <p>Для каждого уровня риска загрузите результаты одного набора испытаний. Учитываются только закреплённые версии профилей, доступная память, предел времени и минимум пройденных проверок. Среди подходящих выбирается лучший результат, затем меньший расход токенов. При отсутствии совпадения вызов остановится.</p>
   <p>Загрузка заменяет ручное назначение для этой пары. В сравнении таблиц показан лидер испытаний до проверки доступности профилей проекта и MCP.</p>
   {risks.map(key=>{
    const id=selected+"/"+key, trial=benchmarks[id];
    return <section key={id}><b>{title(selected)} · {title(key)}</b>
    {trial&&<><p>Нужно пройти {trial.minimumPassed} из {trial.cases} · до {trial.memoryMiB} МиБ · до {trial.maxMillis} мс</p>
    {trial.samples.map(s=><p key={s.source}>{title(s.source)} · {s.profile} · {s.revision} · {s.passed}/{trial.cases} · {s.tokens} токенов · {s.millis} мс · {s.memoryMiB} МиБ</p>)}
    {edit&&<button type="button" disabled={busy} onClick={()=>{const next={...benchmarks};delete next[id];setBenchmarks(next);show(undefined);}}>Снять автоматический выбор</button>}</>}
    {edit&&<label>Результаты · JSON<input type="file" accept=".json" disabled={busy} onChange={async e=>{
     const file=e.target.files?.[0];e.target.value="";if(!file)return;
     wait(true);fail("");
     try{
      if(file.size>10000||!base||!revision)throw Error("Проверьте размер файла.");
      const next={...benchmarks,[id]:JSON.parse(await file.text())},manual={...routes};delete manual[id];
      await comparePractice(c.token,c.team.id,base.document,{...revision.document,skills,decisions:rows,hitPolicy:policy,riskModels:manual,riskFloors:floors,benchmarks:next});
      setRoutes(manual);setBenchmarks(next);show(undefined);tell("Испытания проверены по формату. Сохраните версию после сравнения правил.");
     }catch(err){fail(problem(err));}finally{wait(false);}
    }}/></label>}</section>;
   })}
  </details>
  <details><summary>Выбор модели по риску · {title(selected)}</summary>
    <p>Выберите источник профиля из паспорта проекта. Роль исполнителя и её права сохраняются. Если роли используют одну модель, изменение источника не снижает расход. Для MCP нужен совместимый профиль Codex.</p>
    <div className="dm-controls">{risks.map(key=>{
      const id=selected+"/"+key;
      return <label key={id}>{title(key)}<select disabled={!edit||!!benchmarks[id]} value={routes[id]??""} onChange={e=>{
        const next={...routes};if(e.target.value)next[id]=e.target.value;else delete next[id];setRoutes(next);show(undefined);
      }}><option value="">Профиль исполнителя</option>{["analyst","lead","architect","developer","sdet","qa","devops","operations"].map(r=><option key={r} value={r}>{title(r)}</option>)}</select></label>;
    })}</div>
   </details>
  {control&&catalog&&<details><summary>Каталог операций и зависимостей · {title(selected)}</summary>
    <p>Входы · {control.inputs.map(title).join(", ")||"Исходная задача"}</p>
    <p>Обязательные роли · {control.roles.map(title).join(", ")}</p>
    <p>Базовый контроль · {control.checks.map(title).join(", ")}</p>
    <p>Зависимые этапы · {stages.filter(s=>catalog.stages[s]?.sources.includes(selected)).map(title).join(", ")||"Нет"}</p>
    <div className="dm-scroll"><table><thead><tr><th>Зарегистрированная операция</th><th>Исполнитель</th><th>Входы</th><th>Выходы</th></tr></thead><tbody>
    {catalog.operations.map(o=><tr key={o.key}><td>{opLabel(o.key)}<small>{o.key} · v{o.revision}</small></td><td>{o.kinds.map(k=>({SERVICE:"Сервис",HUMAN:"Человек",AGENT:"Цифровой специалист"}[k]??k)).join(", ")}</td><td>{o.inputs.join(", ")}</td><td>{o.outputs.join(", ")}</td></tr>)}</tbody></table></div>
    <small>Политика обязательных зависимостей · {catalog.sha.slice(0,12)}. Дополнительные проверки назначаются в таблице решений.</small>
   </details>}
  </div>
  <div hidden={section!=="Правила"}>
  {!recipe&&methodLibrary[selected]&&<p>Методика команды · {methodLibrary[selected].name} · {methodLibrary[selected].instruction}</p>}
  {recipe&&<p><a target="_blank" rel="noreferrer" href={"https://github.com/bmad-code-org/BMAD-METHOD/blob/"+bmadVersion+"/"+recipe.file}>{recipe.name}</a> · {recipe.instruction}</p>}
  <p>Политика DMN · {edit?select("Политика DMN",policy,policies,v=>{setPolicy(v);show(undefined);}):policy} · {({FIRST:"Первое совпадение",UNIQUE:"Пересечения запрещены",COLLECT:"Объединить совместимые назначения",PRIORITY:"Приоритет имеют эксперт, затем роль ревью, свежая проверка и контроль в порядке таблицы приоритетов"})[policy]}.</p>
  <details><summary>Как принимается решение</summary>
   <ol><li>Вид изменений и риск определяют применимые строки на конкретном этапе и операции.</li><li>При PRIORITY сначала сравнивается требование автора-эксперта, затем ревью (эксперт, архитектор, QA, лид, разработчик, автовыбор), затем запрет повторного использования и вид проверки (обязательные связи, негативные тесты, аудит, связи, отказы, совместимость, базовая).</li><li>При COLLECT объединяются совместимые выходы. Противоречащие назначения отклоняются при сохранении.</li><li>Контроль с блокировкой возвращает замечание в процесс. Аудит добавляет наблюдения и сохраняет возможность автоматической сборки.</li></ol>
  </details>
  <p> Вход при подготовке определяется по зависимостям, при доработке по предыдущей редакции, при ревью по изменённым файлам. Для нескольких значений риска или входа удерживайте Ctrl. Пустой выбор означает любое значение. Обязательные проверки и согласования сохраняются.</p>
  <div className="dm-scroll"><table><thead><tr><th>Правило</th>{fields.map(k=><th key={k}>{heading[k]}</th>)}{edit&&<th>Порядок</th>}</tr></thead><tbody>
  {rows.map((r,i)=><tr key={r.id} data-active={r.stage===selected}><td>{r.id}</td>
   {fields.map(k=><td key={k}>{edit&&(k==="risk"||k==="change")?<select multiple size={3} aria-label={heading[k]+" · "+r.id} value={r[k].split(",")} onChange={e=>{
    const values=Array.from(e.currentTarget.selectedOptions,x=>x.value).filter(x=>x!=="*");
    update(rows.map((old,j)=>j===i?{...old,[k]:values.join(",")||"*"}:old));
   }}>{options(r,stages)[k].filter(x=>x!=="*").map(x=><option key={x} value={x}>{title(x)}</option>)}</select>:edit?select(heading[k]+" · "+r.id,r[k],options(r,stages)[k],v=>update(rows.map((old,j)=>j===i?normalize({...old,[k]:v},stages):old))):title(r[k])}</td>)}
   {edit&&<td><button type="button" disabled={!i} aria-label={"Поднять "+r.id} onClick={()=>move(i,i-1)}>↑</button>
    <button type="button" disabled={i===rows.length-1} aria-label={"Опустить "+r.id} onClick={()=>move(i,i+1)}>↓</button>
    <button type="button" aria-label={"Удалить "+r.id} onClick={()=>update(rows.filter((_,j)=>j!==i))}>×</button></td>}</tr>)}
  <tr><td>Базовое</td><td colSpan={10}>Все остальные случаи · автоматизация по доступным данным, штатное ревью и навыки, повторное использование после сверки.</td></tr>
  </tbody></table></div>
  </div>
  {edit&&section!=="Мониторинг"&&<div className="dm-controls"><button type="button" className="primary" disabled={!dirty||!!invalid} onClick={()=>void save()}>Сохранить версию команды</button>
  <button type="button" disabled={!dirty} onClick={()=>{setSkills(revision.document.skills??[]);setPolicy(revision.document.hitPolicy??"FIRST");setFloors(revision.document.riskFloors??{});setRoutes(revision.document.riskModels??{});setBenchmarks(revision.document.benchmarks??{});update(revision.document.decisions??[]);}}>Отменить правки</button>
  <label>Сравнить с версией<input type="number" min={0} max={revision.version} value={version} onChange={e=>versionOf(Number(e.target.value))}/></label>
  <button type="button" onClick={async()=>{try{setBase((await readPractice(c.token,c.team.id,version)).revision);show(undefined);tell("Для сравнения выбрана версия "+version);}catch(e){fail(problem(e));}}}>Выбрать</button>
  {base.version<revision.version&&<button type="button" onClick={()=>{setPolicy(base.document.hitPolicy??"FIRST");setFloors(base.document.riskFloors??{});setRoutes(base.document.riskModels??{});setBenchmarks(base.document.benchmarks??{});update(base.document.decisions??[]);}}>Восстановить таблицу версии {base.version} в черновике</button>}</div>}
  {invalid&&<p role="alert">{invalid}</p>}{notice&&<p role="status">{notice}</p>}
  <div hidden={section!=="Симулятор"}>
  <h3>Проверка всех сочетаний правил</h3>
  <p>Сравнение с версией {base.version} для каждого этапа, риска, типа изменений и операции. Учитываются минимальный риск и профиль модели. Закреплённые версии черновиков и назначения методик из BPMN проверяются отдельно в сценарии.</p>
  <button type="button" disabled={busy||!!invalid} onClick={()=>void checkMatrix()}>Сравнить таблицы решений</button>
  {report&&<>
   <p role="status">Проверено · {report.combinations}. Изменений · {report.changes.length}. Базовое правило · {report.defaults}. Сняты проверки в сочетаниях · {report.changes.filter(x=>x.removed.length).length}.</p>
   {!!report.unreachable.length&&<p className="notice">Правила без совпадений · {report.unreachable.join(", ")}</p>}
   {!!report.changes.length&&<><label>Этап <select value={filter} onChange={e=>filterMatrix(e.target.value)}>
    <option value="">Все этапы</option>{stages.map(s=><option key={s} value={s}>{title(s)}</option>)}</select></label>
   <div className="dm-scroll"><table><thead><tr><th>Этап и вход</th><th>Правило</th><th>Изменения</th></tr></thead><tbody>
    {report.changes.filter(x=>!filter||x.input.stage===filter).map(x=><tr key={JSON.stringify(x.input)}>
     <td>{title(x.input.stage)}<small>{[x.input.phase,x.input.change,x.input.risk].map(title).join(" · ")}</small></td>
     <td>{x.previous} → {x.candidate}</td><td>{x.removed.map(k=><strong key={k}>− {title(k)} </strong>)}{x.added.map(k=><span key={k}>+ {title(k)} </span>)}
     {[["Риск",x.riskBefore,x.riskAfter],["Профиль роли",x.modelBefore,x.modelAfter],["BMAD",x.methodBefore,x.methodAfter],
      ["Ревью",x.reviewerBefore,x.reviewerAfter],["Автор",x.authorBefore,x.authorAfter],["Повторное использование",x.reuseBefore,x.reuseAfter]]
      .filter(([,a,b])=>a!==b).map(([field,a,b])=><div key={field}>{field} · {title(a)} → {title(b)}</div>)}</td>
    </tr>)}
   </tbody></table></div></>}
  </>}
  <h3>Симулятор BPMN</h3>
  <p>Без запуска агентов и записи в проект. Значения риска и входа действуют на этапах без условий из файла. Для согласований моделируется прохождение доступных ролей. Доработка моделируется на выбранном этапе.</p>
  <div className="dm-controls">
   <label>Сценарий задачи · JSON<input type="file" accept=".json" disabled={busy} onChange={async e=>{
    const f=e.currentTarget.files?.[0];e.currentTarget.value="";if(!f)return;
    show(undefined);setStory(undefined);fail("");wait(true);
    try{if(f.size>65536)throw Error();setStory(scenarioFile(await f.text(),stages));}
    catch{fail("Проверьте JSON сценария, уникальность этапов и размер до 64 КиБ.");}finally{wait(false);}
   }}/></label>
   {story&&<div>{story.title}{[...story.overrides].map(([key,v])=><p key={key}>{[key,v.risk,v.change].map(title).join(" · ")}</p>)}<button type="button" onClick={()=>{setStory(undefined);show(undefined);}}>Сбросить сценарий</button></div>}
   <label>Риск {select("Риск сценария",risk,risks,s=>{setRisk(s);show(undefined);})}</label>
   <label>Вход {select("Вход сценария",change,changes,s=>{setChange(s);show(undefined);})}</label>
   <label>Вариант<select value={scenario} onChange={e=>{setScenario(e.target.value as Scenario);show(undefined);}}><option value="pass">Успех</option><option value="repair">Доработка</option><option value="fail">Отказ проверки</option><option value="timeout">Тайм-аут шлюза</option><option value="length">Длинный ответ</option><option value="budget">Пауза по бюджету</option><option value="reject">Отклонение человеком</option></select></label>
   {scenario==="repair"&&<label>Раундов<input type="number" min={1} max={6} value={rounds} onChange={e=>{setRounds(Math.min(6,Math.max(1,Math.floor(+e.target.value))));show(undefined);}}/></label>}
   <label>Вызовов на задание без истории<input type="number" min="1" max="8192" value={batches} onChange={e=>count(Math.min(8192,Math.max(1,Math.floor(+e.target.value))))}/></label>
   <label>Токенов без замеров<input type="number" min="1" max="10000000" value={cost} onChange={e=>price(Math.min(10000000,Math.max(1,Math.floor(+e.target.value))))}/></label>
   {detail&&<label><input type="checkbox" checked={remaining} onChange={e=>{limit(e.target.checked);show(undefined);}}/> От текущей задачи</label>}
   <button type="button" className="primary" disabled={!!invalid} onClick={()=>void run()}>Быстрый расчёт</button>
   {(detail||draft)&&<button type="button" disabled={!!invalid||busy} onClick={()=>void run(true)}>Воспроизвести в Flowable</button>}
  </div>
  {(detail||draft)&&<p>Flowable воспроизводит переходы на отдельной базе в памяти. Сервисы и ответы агентов имитируются. Сбой останавливает расчёт у выбранного задания. Сценарий доработок проверяет ветвление без учёта лимита реальных попыток.</p>}
  {trace&&<p>Flowable · повторено шагов истории {trace.replayed} · доработок {trace.repairs} · схема {trace.sha256.slice(0,12)}</p>}
  {result&&path&&<>
   <h4>{result.name} · {path.tasks.length} шагов · {path.stop}</h4>
   <p>Оценка по сценарию. Для операции этапа используются взвешенная медиана и 90-й процентиль среднего расхода на вызов по строкам замеров. При отсутствии данных применяется значение формы. Выбранный второй запуск также попадает в выборку. Для верхней оценки берётся большее из заданного числа вызовов и 90-го процентиля по заданиям. Порции и повторы учитываются по ключу задания. Это не гарантированный предел.</p>
   <div className="dm-scroll"><table><thead><tr><th>Правила</th><th>Вызовы</th><th>Токены</th><th>Задачи человека</th></tr></thead>
   <tbody>{plans.map((p,i)=><tr key={i}><td>{i?dirty?"Черновик":"Версия "+revision.version:"База "+base.version}</td><td>{p.low} – {p.high}</td><td>{num(p.min)} – {num(p.max)}</td><td>{p.human}</td></tr>)}</tbody></table></div>
   <CapacityPanel plan={plans[1].result}/>
   {projection&&<details><summary>Прогноз по истории · медиана {num(projection.median)} · P90 {num(projection.p90)} токенов</summary>
    <p>512 повторных выборок по этапу и операции из загруженных запусков. В расчёт входят все порции и исправления задания. Сценарий предполагает вызов для каждого потенциального задания модели и независимость заданий.</p>
    <p>Из {projection.orders} заданий без истории · {projection.fallback} (взята верхняя оценка), с 1–2 примерами · {projection.sparse}, с исключёнными неполными замерами · {projection.incomplete}.</p>
    {projection.over!=null&&<p>Превышение {active?"остатка бюджета":"бюджета"} {num(budget)} токенов в {projection.over}% выборок.</p>}
    <small>Это оценка чувствительности к размеру заданий. Для начатого задания взята полная стоимость. Успех проверок, время ожидания и качество модели не прогнозируются.</small>
   </details>}
   {plans[1].result.some(r=>r.missing>0)&&<p className="notice">Есть неполные измерения. Прогноз использует только известные объёмы.</p>}
   {Number(detail?.passport?.policy.operationBudget)>0&&<p>Заданий с риском превышения лимита операции · {plans[1].result.filter(r=>r.high*r.unit>=Number(detail?.passport?.policy.operationBudget)).length}. Уже потраченный объём текущего задания в расчёт не входит.</p>}
   {plans[0].max!==plans[1].max&&<p>Изменение верхней оценки · {num(plans[1].max-plans[0].max)} токенов. {delta.some(d=>d.removed.length)?"Есть исключённые проверки. Сравните условия вручную.":"Сравните также роли и методики."}</p>}
   <details><summary>Изменения правил · {delta.length}</summary>{delta.map(d=><p key={d.stage+d.phase}>{title(d.stage)} · {title(d.phase)} · {d.added.map(x=>" + "+title(x))}{d.removed.map(x=>" − "+title(x))}{d.risk?" · изменён риск":""}{d.expert?" · изменён исполнитель":""}{d.method?" · изменена методика":""}</p>)}</details>
   <details><summary>Переходы · {path.branches.length}</summary>{path.branches.map((s,i)=><div key={i}>{s}</div>)}</details>
   <div className="dm-scroll"><table><thead><tr><th>Этап и действие</th><th>Исполнитель</th><th>Основание</th><th>Вызовы</th><th>Токены</th></tr></thead>
   <tbody>{plans[1].result.map(({task:t,selected:s,reason,unit,low,high,observed},i)=><tr key={i} data-active={t.artifactType===selected}>
    <td>{title(t.artifactType)}<small>{t.name||opLabel(t.operation)}</small></td>
    <td>{t.kind==="SERVICE"?"Сервис":title(t.role)||t.assignee||"Человек"}{s&&s.rule.review!=="AUTO"&&s.rule.review!=="EXPERT"&&<small>При доступном слоте · {title(s.rule.review)}</small>}</td>
    <td>{reason}{s&&<details><summary>{s.rule.id==="default"?"Базовое":s.rule.id} · почему</summary>
      <p>Риск · {title(s.facts.risk)} · версия правил {s.version}</p><p>{s.hitPolicy} · {s.matches?.join(", ")||"базовое правило"}</p><p>{s.steps.map(title).join(" → ")}</p><p>{s.controls.map(title).join(" · ")}</p>
      <small>Базовая версия · {plans[0].result[i].selected?.rule.id}</small></details>}</td>
    <td>{low===high?low:low+" – "+high}</td><td>{num(high*unit)}{high>0&&<small>{observed?"Замеров · "+observed:"Допущение"}</small>}</td></tr>)}</tbody></table></div>
  </>}
  </div>
  <div hidden={section!=="Мониторинг"}><h3>Сравнить фактические запуски</h3>
   <button type="button" onClick={async()=>{try{setHistory(await instances(c));}catch(e){fail(problem(e));}}}>Загрузить список</button>
   {!!history.length&&<select aria-label="Второй запуск" value={project} onChange={async e=>{const id=e.target.value;setProject(id);compare(undefined);if(id){wait(true);try{compare(await monitoringSnapshot(c,id));}catch(e){fail(problem(e));}finally{wait(false);}}}}><option value="">Выберите запуск</option>{history.map(h=><option key={h.id} value={h.id}>{h.storyTitle??h.id}</option>)}</select>}
   {detail&&<Actual d={detail}/>}{other&&<Actual d={other}/>}
  </div>
  {error&&<p role="alert">{error}</p>}
  </fieldset></>;
}
export function Actual({d}:{d:Detail}){
 const usage=d.passport?.usage??[],timed=usage.map(u=>Date.parse(u.startedAt??"")).filter(Number.isFinite);
 const end=Date.parse(d.instance.updatedAt),minutes=timed.length?Math.round((end-Math.min(...timed))/60000):-1;
 const checks=d.work.filter(w=>["artifact.validate","sandbox.test"].includes(w.operation)&&w.state==="COMPLETE");
 return <><p><b>{d.instance.storyTitle??d.instance.id} · BPMN {d.publication.draftVersion} · правила {d.practiceVersion??0}</b><br/>
 {num(usage.reduce((a,u)=>a+u.calls,0))} вызовов · {num(usage.reduce((a,u)=>a+(u.input??0)+(u.output??0),0))} токенов по замерам ·
 {minutes>=0?" от первого вызова до обновления "+minutes+" мин · ":" "}успешных проверок {checks.filter(w=>w.result.verdict==="PASS").length} из {checks.length}</p>
 <details><summary>Результаты редакций по навыкам</summary>
 <p>Учитываются редакции с подтверждённым автором задания и совпавшей контрольной суммой. Одна редакция может включать несколько навыков. Отказ сам по себе не устанавливает причину.</p>
 <div className="dm-scroll"><table><thead><tr>{["Этап","Роль и профиль","Навык и версия правил","Редакции","Принято","Отклонено","Устарело","Без итога"].map(k=><th key={k}>{k}</th>)}</tr></thead>
 <tbody>{skillOutcomes(d).map((r,i)=><tr key={i}><td>{title(r.stage)}</td><td>{title(r.role)}<small>{r.profile}</small></td>
 <td>{r.skill} · v{r.version}</td><td>{r.count}</td><td>{r.accepted}</td><td>{r.rejected}</td><td>{r.stale}</td><td>{r.count-r.accepted-r.rejected-r.stale}</td></tr>)}</tbody></table></div></details>
 <details><summary>Расход по исполнителям и моделям</summary>
 <p>Повторы чтений и исправления формата помогают найти дорогие операции. Качество результата оценивается по проверкам артефакта.</p>
 <div className="dm-scroll"><table><thead><tr>{["Этап","Роль и модель","Вызовы","Токены","Исправления","После сбоя","Повторные чтения","Без подтверждения"].map(k=><th key={k}>{k}</th>)}</tr></thead>
 <tbody>{modelCosts(usage).map((r,i)=><tr key={i}><td>{title(r.stage)}</td><td>{title(r.role)}<small>{r.model}</small></td>
 <td>{r.calls}</td><td>{r.missing?"≥ ":""}{num(r.tokens)}</td><td>{r.repairs}</td><td>{r.priorFailure}</td><td>{r.repeats}</td><td>{r.unknown}</td></tr>)}</tbody></table></div></details>
 <details><summary>Затраты, возвраты и причины повторов по этапам</summary><div className="dm-scroll"><table>
 <thead><tr>{["Этап","Вызовы","Токены","Повторные попытки","Доработки","Использовано заключений","Успех / отказ","Что проверить"].map(t=><th key={t}>{t}</th>)}</tr></thead>
 <tbody>{mine(d).map(m=><tr key={m.stage}><td>{title(m.stage)}</td><td>{m.calls}</td><td>{m.missing?"≥ ":""}{num(m.tokens)}<small>Из кеша · {num(m.cached)}</small></td><td>{m.attempts}</td><td>{m.repairs}</td><td>{m.replay}</td><td>{m.passes} / {m.rejects}</td><td>{m.advice}<small>{m.top}</small></td></tr>)}</tbody>
 </table></div></details></>;
}
type MethodResult={method:string;revision:string;inputDigest:string;next:string;steps:{action:string;missing:number;examples:string[]}[]};
const actions:Record<string,string>={INPUTS:"Входные редакции",REFERENCES:"Связи",TYPED:"Формат",OUTPUT:"Результат этапа",FAILURE:"Ошибки HTTP",REVIEW:"Передать на ревью"};
type Observation={measure:string;count:number;examples:string[];artifactSha256:string};
const measures:Record<string,string>={UNTYPED_OBJECTS:"Не распознаны типизированные поля",UNRESOLVED_REFERENCES:"Объекты с неоднозначными или отсутствующими ссылками в доступных данных",UNBOUND_FILES:"Файлы без привязки к объекту",STRUCTURAL_AUDIT:"Структурные наблюдения",NO_REQUIREMENT_PATH:"Нет пути к требованию",NO_EXPLICIT_HTTP_ERROR:"Нет явного примера ошибки HTTP",HTTP_ERROR_WITHOUT_AUTOTEST:"Ошибки HTTP без связи с автотестом",NO_BASELINE:"Нет исходной редакции",CHANGED_OR_REMOVED:"Изменено или удалено"};
export function Explain({work}:{work:Detail["work"]}){
 return <details className="decisions"><summary>Фактические решения и проверки · {work.length}</summary>
 <div className="dm-scroll"><table><thead><tr><th>Операция</th><th>Результат</th><th>Основание</th></tr></thead><tbody>
 {work.map(w=>{
  const d=choice(w),m=w.result._sdd as {role?:string;artifactType?:string;reviewRoute?:string;reviewReason?:string;modelCalled?:boolean;inference?:{modelCalled?:boolean;mode?:string};receipt?:{checks?:{ruleId:string;status:string}[]}}|undefined;
  const meta=w.result._sdd as {modelProfile?:string;affectedCount?:number;affectedObjects?:string[];cachedChecks?:string[];control?:Observation;observations?:Observation[];inference?:{control?:Observation;observations?:Observation[];methodResult?:MethodResult}}|undefined;
  const method=meta?.inference?.methodResult;
  const observations=meta?.observations??meta?.inference?.observations;
  const control=meta?.control??meta?.inference?.control;
  return <tr key={w.taskId}><td>{title(d?.facts.stage??m?.artifactType??"")} · {opLabel(w.operation)}<small>{title(m?.role??"")}</small></td>
  <td>{String(w.result.verdict??m?.reviewRoute??m?.inference?.mode??w.state)}{(m?.modelCalled===false||m?.inference?.modelCalled===false)&&<small>Без модели</small>}</td>
  <td>{d?<details><summary>Почему · {d.rule.id==="default"?"базовое правило":d.rule.id} · v{d.version}</summary>
   <p>{[d.facts.phase,d.facts.change,d.facts.risk].map(title).join(" · ")}</p>
   <p>{d.hitPolicy??"FIRST"} · {d.matches?.join(", ")||"базовое правило"}</p><p>{d.steps.map(title).join(" → ")}</p><small>План проверок · {d.controls.map(title).join(" · ")}</small>
   {method&&<details><summary>BMAD · {title(method.method)} · {method.revision}</summary>
    {method.steps.map(s=><p key={s.action}>{actions[s.action]??s.action} · {s.missing?"проверить "+s.missing:"без замечаний"}<small>{s.examples.join(", ")}</small></p>)}
    <strong>{method.next==="REVIEW"?"Передать на ревью":"Сначала проверить · "+actions[method.next]}</strong>
    <small>Входные данные · {method.inputDigest.slice(0,12)}</small></details>}
   {meta?.modelProfile&&<p>Профиль модели · {meta.modelProfile}</p>}
   {meta?.affectedCount!=null&&<p>Затронуто объектов · {meta.affectedCount} · {meta.affectedObjects?.join(", ")}</p>}
   {!!meta?.cachedChecks?.length&&<p>Повторно использованы проверки · {meta.cachedChecks.map(title).join(", ")}</p>}
   {observations&&observations.length>1?<details><summary>Результаты проверок · {observations.length}</summary>
    {observations.map(o=><p key={o.measure} title={o.artifactSha256}>{measures[o.measure]??o.measure} · {o.count}<small>{o.examples.join(", ")}</small></p>)}
    <small>Наблюдения по доступной редакции. Для приёмки нужны обязательные проверки процесса.</small></details>:control&&<p title={control.artifactSha256}>{measures[control.measure]??control.measure} · {control.count} {control.examples.join(", ")} · SHA-256 {control.artifactSha256.slice(0,12)}</p>}
   <small>{m?.reviewReason} · {d.digest.slice(0,12)}</small></details>:m?.receipt?.checks?.map(x=>x.ruleId+" "+x.status).join(", ")||m?.reviewReason||"По маршруту BPMN · без записи DMN"}</td></tr>;
 })}</tbody></table></div></details>;
}
