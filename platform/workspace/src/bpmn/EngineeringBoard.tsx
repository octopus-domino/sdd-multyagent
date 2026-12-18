import {useEffect,useState} from "react";
import {ApiFailure,errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import {readPractice,savePractice,simulate,type Revision} from "./practice-api";
import {artifactNames,roles,opLabel} from "./RuntimeRoute";
import {instances,publicationSources,detail as loadDetail,type Detail,type Route,type Instance} from "./runtime-api";
import {scenarioFile,choice,labels,empty,fields,options,normalize,issue,walk,methods,changes,risks,phases,estimates,type Choice,type Rule,type Field,type Scenario} from "./decisions";
import {importDMN,exportDMN,expand} from "./dmn";
import {recipes,revision as bmadVersion} from "./delivery";
import {templates} from "./template-library";
import "./decisions.css";

const stages=Object.keys(artifactNames);
const title=(s:string)=>artifactNames[s]??labels[s]??roles[s]??s;
const heading:Record<Field,string>={stage:"Этап BPMN",risk:"Риск",change:"Вход",phase:"Операция",generation:"Автор",review:"Ревью",reuse:"Заключение",check:"Фокус",method:"BMAD"};
const num=(n:number)=>n.toLocaleString("ru-RU");
const focus="SDD_Pilot_Focused_Overview";
function problem(e:unknown){
 if(e instanceof ApiFailure){
  if(e.code==="bpmn-decision-shadowed")return "Предыдущие строки полностью перекрывают одно из правил. Измените порядок.";
  if(e.status===409)return "Версия уже изменилась. Выгрузите свою таблицу и обновите страницу.";
  if(e.code==="bpmn-decision-invalid")return "Проверьте значения и допустимые роли в таблице решений.";
  return errorText(e);
 }
 return e instanceof Error?e.message:"Не удалось выполнить операцию";
}
function select(name:string,value:string,values:string[],onChange:(s:string)=>void){
 return <select aria-label={name} title={name} value={value} onChange={e=>onChange(e.target.value)}>{values.map(v=><option key={v} value={v}>{title(v)}</option>)}</select>;
}
function download(rows:Rule[]){
 const a=document.createElement("a");
 a.href=URL.createObjectURL(new Blob([exportDMN(rows)],{type:"application/xml"}));a.download="sdd-engineering.dmn";a.click();
 setTimeout(()=>URL.revokeObjectURL(a.href),1000);
}
type Props={c:AuthoringConnection;detail?:Detail;stage?:string;draft?:()=>Promise<{route:Route;focused:boolean;name:string}>};
export function Decisions(props:Props){
 const [open,set]=useState(false);
 return <details className="panel decisions" onToggle={e=>{if(e.currentTarget.open)set(true);}}>
  <summary>Инженерные проверки · DMN, BMAD и симулятор</summary>
  {open&&<Board {...props}/>}
 </details>;
}
function Board({c,detail,stage,draft}:Props){
 const [revision,setRev]=useState<Revision>(),[base,setBase]=useState<Revision>(),[rows,setRows]=useState<Rule[]>([]);
 const [notice,tell]=useState(""),[error,fail]=useState(""),[busy,wait]=useState(false);
 const [selected,choose]=useState(stage&&stages.includes(stage)?stage:"code");
 useEffect(()=>{if(stage&&stages.includes(stage))choose(stage);},[stage]);
 const [story,setStory]=useState<ReturnType<typeof scenarioFile>>();
 const [risk,setRisk]=useState("STANDARD"),[change,setChange]=useState("DOCUMENT"),[scenario,setScenario]=useState<Scenario>("pass");
 const [result,show]=useState<{before:Choice[];after:Choice[];route:Route;focused:boolean;name:string}>();
 const [cost,price]=useState(10000),[batches,count]=useState(3),[history,setHistory]=useState<Instance[]>([]),[other,compare]=useState<Detail>();
 const [remaining,limit]=useState(!!detail?.work.some(w=>["PENDING","UNKNOWN","CLAIMED"].includes(w.state)));
 const [project,setProject]=useState("");
 const [version,versionOf]=useState(0);
 useEffect(()=>{
  const ctrl=new AbortController();
  void readPractice(c.token,c.team.id,-1,ctrl.signal).then(async index=>{
   const live=detail?.practiceVersion??index.latest;
   const pinned=live===index.latest?index.revision:(await readPractice(c.token,c.team.id,live,ctrl.signal)).revision;
   if(!ctrl.signal.aborted){setBase(pinned);setRev(index.revision);setRows(index.revision.document.decisions??[]);versionOf(live);}
  }).catch(e=>{if(!ctrl.signal.aborted)fail(problem(e));});
  return ()=>ctrl.abort();
 },[c.token,c.team.id,detail?.practiceVersion]);
 if(!revision||!base)return <p role="status">{error||"Загрузка версий…"}</p>;
 const invalid=issue(rows,stages),dirty=JSON.stringify(rows)!==JSON.stringify(revision.document.decisions??[]);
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
   const next=await savePractice(c.token,c.team.id,revision.version,{...revision.document,decisions:rows});
   setRev(next);setRows(next.document.decisions??[]);show(undefined);
   tell("Сохранена версия команды "+next.version+". Действующие запуски сохраняют прежнюю версию до переключения в паспорте.");
  }catch(e){fail(problem(e));}finally{wait(false);}
 };
 async function run(){
  if(!revision||!base||busy||invalid)return;
  wait(true);fail("");show(undefined);
  try{
   const data=detail?.route?{route:detail.route,focused:detail.publication.sourceMembers.some(m=>m.key===focus),name:detail.instance.storyTitle??detail.instance.id}:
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
   const [before,after]=await Promise.all([simulate(c.token,c.team.id,base.version,base.document.decisions??[],cases,ctrl.signal),
     simulate(c.token,c.team.id,revision.version+(dirty?1:0),rows,cases,ctrl.signal)]);
   show({...data,before,after});
  }catch(e){fail(problem(e));}finally{wait(false);}
 }
 const start=remaining?detail?.work.find(w=>["PENDING","UNKNOWN","CLAIMED"].includes(w.state))?.activityId:undefined;
 const path=result&&walk(result.route,scenario,selected,start);
 const usage=detail?.passport?.usage??other?.passport?.usage??[];
 const plans=result&&path?[result.before,result.after].map(x=>estimates(path.tasks,x,usage,result.focused,cost,batches)):[];
 const recipe=recipes.find(r=>r.stage===selected);
 return <>
  <p>{detail?"В запуске закреплена версия "+base.version+". Показана последняя версия команды для сравнения.":"Правила команды действуют для задач BPMN по типу артефакта и операции. Сохранение создаёт версию команды для новых запусков."} Версия команды {revision.version}{dirty?" · черновик":""}.</p>
  <fieldset disabled={busy}>
  <div className="dm-controls"><label>Этап {select("Этап",selected,stages,choose)}</label>
  {edit&&<button type="button" onClick={()=>insert()}>Добавить правило</button>}
  {edit&&recipe&&<button type="button" onClick={()=>insert(true)}>Добавить методику BMAD</button>}
  <button type="button" disabled={!!invalid} onClick={()=>download(rows)}>Экспорт DMN</button>
  {edit&&<label>Импорт в черновик<input type="file" accept=".dmn,.xml" onChange={async e=>{
   const file=e.target.files?.[0];e.target.value="";if(!file)return;
   try{if(file.size>1500000)throw Error("Файл слишком большой");update(importDMN(await file.text(),stages));}catch(e){fail(problem(e));}
  }}/></label>}</div>
  {recipe&&<p><a target="_blank" rel="noreferrer" href={"https://github.com/bmad-code-org/BMAD-METHOD/blob/"+bmadVersion+"/"+recipe.file}>{recipe.name}</a> · {recipe.instruction}</p>}
  <p>FIRST · Срабатывает первая подходящая строка. Вход при подготовке определяется по зависимостям, при доработке по предыдущей редакции, при ревью по изменённым файлам. Фокус добавляет вопрос эксперту. Обязательные проверки и согласования сохраняются.</p>
  <div className="dm-scroll"><table><thead><tr><th>Правило</th>{fields.map(k=><th key={k}>{heading[k]}</th>)}{edit&&<th>Порядок</th>}</tr></thead><tbody>
  {rows.map((r,i)=><tr key={r.id} data-active={r.stage===selected}><td>{r.id}</td>
   {fields.map(k=><td key={k}>{edit?select(heading[k]+" · "+r.id,r[k],options(r,stages)[k],v=>update(rows.map((old,j)=>j===i?normalize({...old,[k]:v},stages):old))):title(r[k])}</td>)}
   {edit&&<td><button type="button" disabled={!i} aria-label={"Поднять "+r.id} onClick={()=>move(i,i-1)}>↑</button>
    <button type="button" disabled={i===rows.length-1} aria-label={"Опустить "+r.id} onClick={()=>move(i,i+1)}>↓</button>
    <button type="button" aria-label={"Удалить "+r.id} onClick={()=>update(rows.filter((_,j)=>j!==i))}>×</button></td>}</tr>)}
  <tr><td>Базовое</td><td colSpan={10}>Все остальные случаи · автоматизация по доступным данным, штатное ревью и навыки, повторное использование после сверки.</td></tr>
  </tbody></table></div>
  {edit&&<div className="dm-controls"><button type="button" className="primary" disabled={!dirty||!!invalid} onClick={()=>void save()}>Сохранить версию команды</button>
  <button type="button" disabled={!dirty} onClick={()=>update(revision.document.decisions??[])}>Отменить правки</button>
  <label>Сравнить с версией<input type="number" min={0} max={revision.version} value={version} onChange={e=>versionOf(Number(e.target.value))}/></label>
  <button type="button" onClick={async()=>{try{setBase((await readPractice(c.token,c.team.id,version)).revision);show(undefined);tell("Для сравнения выбрана версия "+version);}catch(e){fail(problem(e));}}}>Выбрать</button></div>}
  {invalid&&<p role="alert">{invalid}</p>}{notice&&<p role="status">{notice}</p>}
  <h3>Симулятор BPMN</h3>
  <p>Без запуска агентов и записи в проект. Значения риска и входа действуют на этапах без условий из файла. Для согласований моделируется прохождение доступных ролей. Вариант с доработкой меняет один переход на выбранном этапе.</p>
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
   <label>Вариант<select value={scenario} onChange={e=>setScenario(e.target.value as Scenario)}><option value="pass">Успех</option><option value="repair">Доработка</option><option value="fail">Отказ проверки</option></select></label>
   <label>Вызовов на задание до<input type="number" min="1" max="8192" value={batches} onChange={e=>count(Math.min(8192,Math.max(1,Math.floor(+e.target.value))))}/></label>
   <label>Токенов без замеров<input type="number" min="1" max="10000000" value={cost} onChange={e=>price(Math.min(10000000,Math.max(1,Math.floor(+e.target.value))))}/></label>
   {detail&&<label><input type="checkbox" checked={remaining} onChange={e=>limit(e.target.checked)}/> От текущей задачи</label>}
   <button type="button" className="primary" disabled={!!invalid} onClick={()=>void run()}>Смоделировать</button>
  </div>
  {result&&path&&<>
   <h4>{result.name} · {path.tasks.length} шагов · {path.stop}</h4>
   <p>Оценка по сценарию. Учитывается среднее измеренных входных и выходных токенов той же операции этапа, иначе заданное выше допущение. Фактических вызовов может быть больше из-за повторов.</p>
   <div className="dm-scroll"><table><thead><tr><th>Правила</th><th>Вызовы</th><th>Токены</th><th>Задачи человека</th></tr></thead>
   <tbody>{plans.map((p,i)=><tr key={i}><td>{i?dirty?"Черновик":"Версия "+revision.version:"База "+base.version}</td><td>{p.low} – {p.high}</td><td>{num(p.min)} – {num(p.max)}</td><td>{p.human}</td></tr>)}</tbody></table></div>
   <details><summary>Переходы · {path.branches.length}</summary>{path.branches.map((s,i)=><div key={i}>{s}</div>)}</details>
   <div className="dm-scroll"><table><thead><tr><th>Этап и действие</th><th>Исполнитель</th><th>Основание</th><th>Вызовы</th><th>Токены</th></tr></thead>
   <tbody>{plans[1].result.map(({task:t,selected:s,reason,unit,low,high,observed},i)=><tr key={i} data-active={t.artifactType===selected}>
    <td>{title(t.artifactType)}<small>{t.name||opLabel(t.operation)}</small></td>
    <td>{t.kind==="SERVICE"?"Сервис":title(t.role)||t.assignee||"Человек"}{s&&s.rule.review!=="AUTO"&&s.rule.review!=="EXPERT"&&<small>При доступном слоте · {title(s.rule.review)}</small>}</td>
    <td>{reason}{s&&<details><summary>{s.rule.id==="default"?"Базовое":s.rule.id} · почему</summary>
      <p>{s.steps.map(title).join(" → ")}</p><p>{s.controls.map(title).join(" · ")}</p>
      <small>Базовая версия · {plans[0].result[i].selected?.rule.id}</small></details>}</td>
    <td>{low===high?low:low+" – "+high}</td><td>{num(high*unit)}{high>0&&<small>{observed?"Замеров · "+observed:"Допущение"}</small>}</td></tr>)}</tbody></table></div>
  </>}
  <details><summary>Сравнить фактические запуски</summary>
   <button type="button" onClick={async()=>{try{setHistory(await instances(c));}catch(e){fail(problem(e));}}}>Загрузить список</button>
   {!!history.length&&<select aria-label="Второй запуск" value={project} onChange={async e=>{const id=e.target.value;setProject(id);compare(undefined);if(id){wait(true);try{compare(await loadDetail({...c},id));}catch(e){fail(problem(e));}finally{wait(false);}}}}><option value="">Выберите запуск</option>{history.map(h=><option key={h.id} value={h.id}>{h.storyTitle??h.id}</option>)}</select>}
   {detail&&<Actual d={detail}/>}{other&&<Actual d={other}/>}
  </details>
  {error&&<p role="alert">{error}</p>}
  </fieldset></>;
}
function Actual({d}:{d:Detail}){
 const usage=d.passport?.usage??[],timed=usage.map(u=>Date.parse(u.startedAt??"")).filter(Number.isFinite);
 const end=Date.parse(d.instance.updatedAt),minutes=timed.length?Math.round((end-Math.min(...timed))/60000):-1;
 const checks=d.work.filter(w=>["artifact.validate","sandbox.test"].includes(w.operation)&&w.state==="COMPLETE");
 return <p><b>{d.instance.storyTitle??d.instance.id} · BPMN {d.publication.draftVersion} · правила {d.practiceVersion??0}</b><br/>
 {num(usage.reduce((a,u)=>a+u.calls,0))} вызовов · {num(usage.reduce((a,u)=>a+(u.input??0)+(u.output??0),0))} токенов по замерам ·
 {minutes>=0?" от первого вызова до обновления "+minutes+" мин · ":" "}успешных проверок {checks.filter(w=>w.result.verdict==="PASS").length} из {checks.length}</p>;
}
type Observation={measure:string;count:number;examples:string[];artifactSha256:string};
const measures:Record<string,string>={NO_REQUIREMENT_PATH:"Нет пути к требованию",NO_EXPLICIT_HTTP_ERROR:"Нет явного примера ошибки HTTP",HTTP_ERROR_WITHOUT_AUTOTEST:"Ошибки HTTP без связи с автотестом",NO_BASELINE:"Нет исходной редакции",CHANGED_OR_REMOVED:"Изменено или удалено"};
export function Explain({work}:{work:Detail["work"]}){
 return <details className="decisions"><summary>Фактические решения и проверки · {work.length}</summary>
 <div className="dm-scroll"><table><thead><tr><th>Операция</th><th>Результат</th><th>Основание</th></tr></thead><tbody>
 {work.map(w=>{
  const d=choice(w),m=w.result._sdd as {role?:string;artifactType?:string;reviewRoute?:string;reviewReason?:string;modelCalled?:boolean;inference?:{modelCalled?:boolean;mode?:string};receipt?:{checks?:{ruleId:string;status:string}[]}}|undefined;
  const meta=w.result._sdd as {control?:Observation;inference?:{control?:Observation}}|undefined;
  const control=meta?.control??meta?.inference?.control;
  return <tr key={w.taskId}><td>{title(d?.facts.stage??m?.artifactType??"")} · {opLabel(w.operation)}<small>{title(m?.role??"")}</small></td>
  <td>{String(w.result.verdict??m?.reviewRoute??m?.inference?.mode??w.state)}{(m?.modelCalled===false||m?.inference?.modelCalled===false)&&<small>Без модели</small>}</td>
  <td>{d?<details><summary>Почему · {d.rule.id==="default"?"базовое правило":d.rule.id} · v{d.version}</summary>
   <p>{[d.facts.phase,d.facts.change,d.facts.risk].map(title).join(" · ")}</p>
   <p>{d.steps.map(title).join(" → ")}</p><small>План проверок · {d.controls.map(title).join(" · ")}</small>
   {control&&<p title={control.artifactSha256}>{measures[control.measure]??control.measure} · {control.count} {control.examples.join(", ")} · SHA-256 {control.artifactSha256.slice(0,12)}</p>}
   <small>{m?.reviewReason} · {d.digest.slice(0,12)}</small></details>:m?.receipt?.checks?.map(x=>x.ruleId+" "+x.status).join(", ")||m?.reviewReason||"По маршруту BPMN · без записи DMN"}</td></tr>;
 })}</tbody></table></div></details>;
}
