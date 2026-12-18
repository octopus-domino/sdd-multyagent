import {useEffect,useRef,useState} from "react";
import {errorText} from "../api";
import type {BoardProps} from "./EngineeringBoard";
import type {Area} from "./engineering-center";
import {instances,stageSnapshot,type Instance,type StageSnapshot,type Route,type Usage} from "./runtime-api";
import {readPractice,simulate,type Catalog,type Revision} from "./practice-api";
import {actorLabel,artifactNames,roles,opLabel,stepLabel} from "./RuntimeRoute";
import {changes,choice,labels,phase,phases,risks,type Choice} from "./decisions";
import {expand} from "./dmn";
import {templates} from "./template-library";
import {methodLibrary} from "./method-library";
import {stageView,duration,totals,type StageRow} from "./stage-overview";

type Props=Pick<BoardProps,"c"|"draft"|"routeRevision">&{
 stage:string;choose:(s:string)=>void;run:string;pickRun:(v:string)=>void;
 navigate:(a:Area)=>void;team:Revision;dirty:boolean;catalog?:Catalog;
 risk:string;change:string;setRisk:(r:string)=>void;setChange:(v:string)=>void
};
const states:Record<string,string>={COMPLETE:"Завершено",PENDING:"Ожидает",CLAIMED:"В работе",UNKNOWN:"Заблокировано",CANCELLED:"Отменено",FAIL:"Замечания",PASS:"Пройдено"};
const reasons:Record<string,string>={INITIAL:"Первый вызов",PART:"Следующая порция",FORMAT:"Исправление формата",EXPAND:"Дополнение контекста",CONSULT:"Консультация",AUTO_RETRY:"Автоповтор",OPERATOR_RETRY:"Повтор оператора",UNATTRIBUTED:"Причина не указана",UNKNOWN:"Причина неизвестна"};
const name=(v:string)=>labels[v]??roles[v]??states[v]??reasons[v]??v;
function ScenarioInput({label,values,value,set}:{label:string;values:string[];value:string;set:(v:string)=>void}){
 return <label>{label}<select value={value} onChange={e=>set(e.target.value)}>
  {values.map(v=><option key={v} value={v}>{name(v)}</option>)}</select></label>;
}
const number=(n:number)=>n.toLocaleString("ru-RU");
const tokens=(m:ReturnType<typeof totals>)=>m.calls===0?"—":m.missing===m.calls?"Нет замеров":(m.missing?"≥ ":"")+number(m.input+m.output);
const rule=(d:Choice)=>d.rule.id==="default"?"Базовое правило":d.rule.id;
function UsageLog({rows}:{rows:Usage[]}){
 return <div className="dm-scroll"><table><thead><tr><th>Вызов</th><th>Роль и модель</th><th>Вход</th><th>Из кэша</th><th>Выход</th><th>Основание</th></tr></thead>
 <tbody>{rows.map((u,i)=><tr key={i}><td>{opLabel(u.operation)} × {u.calls}<small>{u.startedAt&&new Date(u.startedAt).toLocaleString("ru-RU")}</small></td>
 <td>{name(u.role)}<small>{u.model||"Без названия"}</small></td>
 {[u.input,u.cached,u.output].map((n,j)=><td key={j}>{n==null?"—":number(n)}</td>)}
 <td>{name(u.dispatchReason||"UNKNOWN")}<small>{u.previousFailure}</small></td></tr>)}</tbody></table></div>;
}
function Operation({row,actual,decision,revision}:{row:StageRow;actual:boolean;decision?:Choice;revision?:Revision}){
 const {step,work,usage}=row,last=work.at(-1),op=step?.operation||last?.operation||"";
 const kind=step?.kind??last?.kind;
 const meta=last?.result?._sdd as {modelCalled?:boolean;modelProfile?:string;reviewRoute?:string;inference?:{modelCalled?:boolean}}|undefined;
 const m=totals(usage);
 const models=[...new Set(usage.map(u=>u.model).filter(Boolean))];
 const noCall=(meta?.modelCalled??meta?.inference?.modelCalled)===false;
 const confirmed=(meta?.modelCalled??meta?.inference?.modelCalled)===true;
 const key=decision&&decision.facts.stage+"/"+decision.facts.risk;
 const profile=key&&(revision?.document.benchmarks?.[key]?"По испытаниям":revision?.document.riskModels?.[key]);
 const agent=kind==="AGENT";
 const mechanism=kind==="HUMAN"?"Человек":m.calls||confirmed?"ИИ":!agent||noCall?"Автоматика":actual&&last?"Вызов не подтверждён":"ИИ по условиям";
 const status=last?name(last.state):"Не достигнуто";
 const retries=work.reduce((n,w)=>n+Math.max(0,(w.attempts??0)-1),0);
 return <tr>
  <td><strong>{stepLabel(step,op)}</strong>
   {step?.instruction&&<details><summary>Задание BPMN</summary>{step.instruction}</details>}
   {decision&&<small>{rule(decision)} · {name(decision.facts.risk)}</small>}
   {decision&&<small>{name(decision.facts.phase==="REVIEW"?decision.rule.review:decision.rule.generation)} · {name(decision.rule.check)}</small>}
  </td>
  <td>{step?.role&&(agent||kind==="HUMAN")?name(step.role):actorLabel(step,last)}{last?.actor&&<small>{last.actor}</small>}</td>
  <td>{mechanism}<small>{models.join(", ")||(noCall?"Без вызова":meta?.modelProfile||(!actual&&agent?profile||"По исполнителю":""))}</small></td>
  {actual&&<>
   <td>{status}{work.length>1&&" × "+work.length}<small>{last?.failureCode||String(last?.result?.verdict?name(String(last.result.verdict)):meta?.reviewRoute??"")}</small>
   {!!retries&&<small>Повторных попыток · {retries}</small>}
   {work.length>1&&<details><summary>Все задания</summary>{work.map(w=><p key={w.taskId}>{name(w.state)} · {w.actor||w.assignee}
    <small>{w.failureCode||String(w.result?.verdict??"")}</small></p>)}</details>}</td>
   <td>{m.calls||"—"}</td><td>{tokens(m)}</td><td>{duration(row.ms)}</td>
  </>}
 </tr>;
}

export function StageOverview({c,stage:selected,choose,run,pickRun,draft,routeRevision,team,dirty,catalog,navigate,risk,change,setRisk,setChange}:Props){
 const [common,setCommon]=useState(false);
 const stage=common?"":selected;
 const [list,setList]=useState<Instance[]>(),[listError,listFail]=useState("");
 const [snapshot,setSnapshot]=useState<StageSnapshot>(),[pinned,pin]=useState<Revision>();
 const [plan,preview]=useState<{route:Route;name:string}>(),[error,fail]=useState(""),[versionError,badVersion]=useState("");
 const [choices,decide]=useState<Choice[]>([]),[decisionError,badRule]=useState("");
 const [refresh,reload]=useState(0),[auto,toggle]=useState(false),[busy,wait]=useState(false);
 const draftRef=useRef(draft);draftRef.current=draft;
 const d=run&&snapshot?.instance.id===run?snapshot:undefined;
 const revision=run?pinned:team;
 const route=run?d?.route:plan?.route;
 const view=stageView(route,stage,d);
 const {metrics:m}=view;
 useEffect(()=>{
  let live=true;
  listFail("");
  void instances(c).then(items=>{if(live)setList([...items].sort((a,b)=>Date.parse(b.updatedAt)-Date.parse(a.updatedAt)));})
   .catch(e=>{if(live)listFail(errorText(e));});
  return ()=>{live=false;};
 },[c.token,c.team.id,refresh]);
 useEffect(()=>{
  const ctrl=new AbortController();
  const signal=ctrl.signal;
  let timer:number|undefined;
  async function load(){
   wait(true);fail("");
   try{
    if(run){
     const result=await stageSnapshot(c,run,signal);
     if(!signal.aborted)setSnapshot(result);
    }else{
     preview(undefined);
     const data=draftRef.current?await draftRef.current():{name:"Типовой процесс SDLC v7",route:expand(templates.map(t=>({key:t.id,xml:t.xml})),"SDD_Pilot_Focused_Overview").route};
     if(!signal.aborted)preview(data);
    }
   }catch(e){if(!signal.aborted)fail(errorText(e));}
   finally{if(!signal.aborted){wait(false);if(auto&&run)timer=window.setTimeout(()=>void load(),30000);}}
  }
  void load();
  return ()=>{ctrl.abort();clearTimeout(timer);};
 },[c.team.id,c.token,run,refresh,routeRevision,auto]);
 useEffect(()=>{
  const ctrl=new AbortController();
  pin(undefined);badVersion("");
  if(run&&d?.practiceVersion!=null)void readPractice(c.token,c.team.id,d.practiceVersion,ctrl.signal).then(result=>{
   if(!ctrl.signal.aborted)pin(result.revision);
  }).catch(e=>{if(!ctrl.signal.aborted)badVersion(errorText(e));});
  return ()=>ctrl.abort();
 },[c.token,c.team.id,run,d?.practiceVersion,refresh]);
 const author=route?.steps.find(s=>s.artifactType===stage&&s.operation==="agent.execute") as {method?:string}|undefined;
 const config=JSON.stringify(team.document);
 useEffect(()=>{
  const ctrl=new AbortController();
  decide([]);badRule("");
  if(!run&&route&&stage){
   const doc=team.document;
   const cases=phases.map(phase=>({stage,phase,risk,change,method:phase==="CREATE"?author?.method:undefined}));
   void simulate(c.token,c.team.id,team.version+(dirty?1:0),doc.decisions??[],cases,ctrl.signal,doc.hitPolicy,doc.riskFloors)
    .then(rows=>{if(!ctrl.signal.aborted)decide(rows);}).catch(e=>{if(!ctrl.signal.aborted)badRule(errorText(e));});
  }
  return ()=>ctrl.abort();
 },[c.token,c.team.id,run,stage,risk,change,config,team.version,dirty,author?.method,!!route,refresh]);
 const method=methodLibrary[stage];
 const skills=revision?.document.skills?.filter(s=>s.stage===stage)??[];
 const recorded=view.work.flatMap(w=>{const x=choice(w);return x?[x]:[];});
 const rules=run?recorded:choices;
 const live=d?.passport?.live?.filter(x=>x.stage===stage)??[];
 const reports=view.work.flatMap(w=>[...(d?.validationRetries?.[w.taskId]??[]).flatMap(r=>r.checks),
  ...((w.result?._sdd as {receipt?:{checks?:{ruleId:string;status:string;message?:string}[]}}|undefined)?.receipt?.checks??[])]);
 return <section className="so">
  <div className="dm-controls">
   <label>Этап<select value={stage} onChange={e=>{setCommon(!e.target.value);if(e.target.value)choose(e.target.value);}}>{Object.entries(artifactNames).map(([v,n],i)=><option key={v} value={v}>{i+1}. {n}</option>)}<option value="">Общие операции · включая Sandbox</option></select></label>
   <label>Источник<select value={run} onChange={e=>{pickRun(e.target.value);pin(undefined);setSnapshot(undefined);}}>
    <option value="">План команды</option>
    {run&&!list?.some(i=>i.id===run)&&<option value={run}>Выбранный запуск</option>}
    {list?.map(r=><option key={r.id} value={r.id}>{r.storyTitle||r.storyId} · {new Date(r.updatedAt).toLocaleDateString("ru-RU")}</option>)}
   </select></label>
   {!run&&!common&&<><ScenarioInput label="Тип входа" values={changes} value={change} set={setChange}/>
    <ScenarioInput label="Риск" values={risks} value={risk} set={setRisk}/></>}
   {run&&<label><input type="checkbox" checked={auto} onChange={e=>toggle(e.target.checked)}/> Каждые 30 с</label>}
   <button type="button" disabled={busy} onClick={()=>reload(v=>v+1)}>Обновить</button>
  </div>
  {listError&&<p role="alert">Список запусков · {listError}</p>}
  {error&&<p role="alert">{error}{d&&" · Остались данные предыдущего обновления."}</p>}
  {busy&&!route&&<p role="status">Загружаю маршрут…</p>}
  {decisionError&&<p role="alert">Расчёт DMN недоступен · {decisionError}</p>}
  {versionError&&<p role="alert">Настройки запуска · {versionError}</p>}
  {(run?d:plan)&&<>
   <h2>{artifactNames[stage]??"Общие операции"} · {run?"Маршрут и исполнение":"План"}</h2>
   <p>{d?(d.instance.storyTitle||d.instance.storyId)+" · правила запуска "+(d.practiceVersion??"не указаны")+" · обновление запуска "+new Date(d.instance.updatedAt).toLocaleString("ru-RU"):plan?.name+" · правила команды "+team.version+(dirty?" · включая черновик":"")}</p>
   {d&&<>
    <div className="so-metrics">
     <div>Задания<strong>{view.work.filter(w=>w.state==="COMPLETE").length} из {view.work.length}</strong>завершено</div>
     <div>Вызовы модели<strong>{d.passport?number(m.calls):"—"}</strong>без замеров · {m.missing}</div>
     <div>Токены<strong>{tokens(m)}</strong>из кэша · {number(m.cached)}</div>
     <div>Время этапа<strong>{duration(view.elapsed)}</strong>с ожиданием</div>
     <div>Повторы заданий<strong>{view.retries}</strong>сбоев и отказов · {view.failed.length}</div>
    </div>
    {live.map(call=><p role="status" key={call.taskKey}>{name(call.role)} · сейчас выполняется · {call.seconds} с</p>)}
    {!!view.failed.length&&<details open><summary>Задания с замечаниями или сбоем · {view.failed.length}</summary>
     {view.failed.map(w=><p key={w.taskId}>{opLabel(w.operation)} · {w.failureCode||name(String(w.result?.verdict||w.state))}</p>)}</details>}
    {!d.route&&<p>Маршрут недоступен. Показаны известные задания и вызовы этапа.</p>}
   </>}
   <p>{common?"Здесь собраны операции без явной привязки к этапу.":"Общие операции, включая Sandbox, доступны в конце списка этапов."} Показаны все ветки BPMN. Условные шаги могут пропускаться.{d?" Время задания включает очередь и повторы. Параллельные интервалы в итоге этапа учитываются один раз.":" Расчёт правил не вызывает агентов."}</p>
   {view.rows.length?<div className="dm-scroll"><table><thead><tr><th>Операция</th><th>Исполнитель</th><th>Механизм и модель</th>{d&&<><th>Состояние</th><th>Вызовы</th><th>Токены</th><th>Время</th></>}</tr></thead>
   <tbody>{view.rows.map(row=><Operation key={row.id} row={row} actual={!!d} revision={revision}
    decision={d?row.work.map(choice).filter(Boolean).at(-1):choices.find(v=>v.facts.phase===phase(row.step?.operation??""))}/>)}</tbody></table></div>:<p>Для этого этапа в маршруте нет операций.</p>}
   {!!view.unbound.length&&<p>Без привязки к заданию · {totals(view.unbound).calls} вызовов. Они учтены в итоге этапа.</p>}
   {d&&!!view.usage.length&&<details><summary>Расход и причины повторных вызовов</summary><UsageLog rows={view.usage}/></details>}
   {!!reports.length&&<details open={reports.some(r=>r.status==="FAIL")}><summary>Результаты проверок · {reports.length}</summary>
    {reports.map((r,i)=><p key={i}><b>{r.ruleId} · {name(r.status)}</b> {r.message}</p>)}</details>}
   {!common&&<><details><summary>Правила DMN и проверки · {d?"зафиксированные решения":"расчёт для выбранных условий"}</summary>
    {!rules.length&&<p>Нет данных о решениях.</p>}
    {rules.map((r,i)=><p key={i}><b>{name(r.facts.phase)} · {rule(r)} · v{r.version}</b> · {name(r.facts.change)} · {name(r.facts.risk)} · {name(r.rule.method)}
     <small>{r.steps?.map(name).join(" → ")}</small><small>{r.controls?.map(name).join(" · ")}</small></p>)}
    {!d&&<p>Каталог проверок · {catalog?.stages[stage]?.checks.map(name).join(" · ")||"Нет данных"}</p>}
   </details>
   <details><summary>BMAD · {method?.name} · {revision?"навыков в настройках этапа "+skills.length:"нет данных о настройках"}</summary>
    <p>Методика из каталога · {method?.instruction}</p>
    <p>Применение методики определяется решением DMN. Включение навыка само по себе не подтверждает его использование.</p>
    {skills.map(s=><details key={s.role+s.name}><summary>{name(s.role)} · {s.name} · {s.enabled?"Включён":"Выключен"}</summary><p>{s.instruction}</p></details>)}
   </details></>}
  </>}
  <p>Перейти к разделу команды{d?" · настройки команды могут отличаться от версии запуска":""}</p>
  <div className="dm-controls">{(["BPMN","DMN","BMAD","Симулятор","Мониторинг"] as Area[]).map(a=><button type="button" key={a} onClick={()=>navigate(a)}>{a}</button>)}</div>
 </section>;
}
