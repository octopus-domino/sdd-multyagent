import {RunPractice} from "./RunPractice";
import {useEffect,useState,type ReactNode} from "react";
import {areas,type Area} from "./engineering-center";
import {Board,Explain,Actual,type BoardProps} from "./EngineeringBoard";
import {instances,monitoringSnapshot,type Instance,type Detail} from "./runtime-api";
import type {AuthoringConnection} from "./authoring-api";
import {errorText} from "../api";
import "./engineering-center.css";

type Props=Omit<BoardProps,"c"|"detail"> & {c?:AuthoringConnection;children:ReactNode;wide?:boolean;onChangeTeam?:()=>void;draftName?:string;onGuard?:(guard:boolean)=>void};
export function EngineeringCenter({c,children,wide,onChangeTeam,draftName,onGuard,...props}:Props){
 const [area,select]=useState<Area|"Этапы SDLC">(props.draft?"BPMN":"Этапы SDLC");
 const [changed,setChanged]=useState(false);
 const [visited,visit]=useState(!props.draft);
 const [run,pickRun]=useState("");
 useEffect(()=>{if(props.draft||wide)select("BPMN");},[!!props.draft,wide]);
 const [monitor,watch]=useState(false);
 const [pending,setPending]=useState(false);
 useEffect(()=>{onGuard?.(changed||pending);},[changed,pending,onGuard]);
 useEffect(()=>{
  if(!changed&&!pending)return;
  function warn(e:BeforeUnloadEvent){e.preventDefault();e.returnValue="";}
  window.addEventListener("beforeunload",warn);
  return ()=>window.removeEventListener("beforeunload",warn);
 },[changed,pending]);
 if(!c)return <>{children}</>;
 function open(next:Area|"Этапы SDLC"){
  if(next==="Мониторинг")watch(true);
  else if(next!=="BPMN")visit(true);
  select(next);
 }
 return <div className="engineering-center">
  <header className="ec-head" hidden={wide}>
   <div><small>{c.team.name} · {c.team.editable?"Настройки команды":"Только просмотр"}</small>
    <h1>Управление инженерным процессом</h1></div>
   {(changed||pending)&&<span role="status" className="ec-pending">{pending?"Обработка…":"Есть несохранённые настройки"}</span>}
   {onChangeTeam&&<button type="button" disabled={pending} onClick={()=>{
    if(!changed||window.confirm("Сменить команду и отказаться от несохранённых настроек?"))onChangeTeam();
   }}>Сменить команду</button>}
  </header>
  <nav className="ec-tabs" aria-label="Управление инженерным процессом" hidden={wide}>
   <button type="button" aria-pressed={area==="Этапы SDLC"} onClick={()=>open("Этапы SDLC")}>Этапы SDLC<small>Операции и расходы</small></button>
   {areas.map(([name,description])=><button type="button" key={name} aria-pressed={name===area}
    onClick={()=>open(name)}>{name}<small>{description}</small></button>)}
  </nav>
  <div hidden={area!=="BPMN"}>{children}</div>
  {visited&&<section className="panel decisions ec-panel" hidden={area==="BPMN"||area==="Мониторинг"}>
   {area==="Симулятор"&&<p><b>Маршрут для расчёта</b> · {draftName??"Стандартный SDLC v7"}. Выберите другой маршрут во вкладке BPMN.</p>}
   <Board {...props} c={c} run={run} pickRun={pickRun} area={area} navigate={open} onDirty={setChanged} onBusy={setPending}/>
  </section>}
  {monitor&&<section className="panel decisions ec-panel" hidden={area!=="Мониторинг"}>
    <Monitor c={c} active={area==="Мониторинг"} run={run} pickRun={pickRun}/>
  </section>}
 </div>;
}

function Monitor({c,active,run:first,pickRun:choose}:{c:AuthoringConnection;active:boolean;run:string;pickRun:(v:string)=>void}){
 const [list,setList]=useState<Instance[]>(),[error,fail]=useState(""),[refresh,reload]=useState(0);
 const [second,compare]=useState("");
 useEffect(()=>{
  if(!active)return;
  let live=true;
  fail("");
  void instances(c).then(items=>{
   if(!live)return;
   setList([...items].sort((a,b)=>Date.parse(b.updatedAt)-Date.parse(a.updatedAt)));
   if(first&&!items.some(i=>i.id===first))choose("");
   compare(id=>id!==first&&items.some(i=>i.id===id)?id:"");
  }).catch(e=>{if(live)fail(errorText(e));});
  return ()=>{live=false;};
 },[c.team.id,c.token,refresh,active,first]);
 function picker(label:string,value:string,set:(v:string)=>void,exclude:string){
  return <label>{label}<select value={value} onChange={e=>set(e.target.value)}>
   <option value="">Выберите запуск</option>
   {list?.map(r=><option key={r.id} value={r.id} disabled={exclude===r.id}>{r.storyTitle||r.storyId} · {new Date(r.updatedAt).toLocaleString("ru-RU")}</option>)}
  </select></label>;
 }
 return <><h2>Мониторинг запусков</h2>
  <p>Показаны данные выбранной команды. Просмотр и сравнение не меняют версии, задания или черновики.</p>
  <div className="dm-controls">{picker("Запуск",first,id=>{choose(id);if(!id)compare("");},second)}
   {first&&picker("Сравнить с",second,compare,first)}
   <button type="button" onClick={()=>reload(v=>v+1)}>Обновить данные</button>
  </div>
  {error?<p role="alert">{error}</p>:!list?<p role="status">Загрузка запусков…</p>:!list.length&&<p>У команды пока нет запусков.</p>}
  {active&&first&&<RunSnapshot key={first+":"+refresh} c={c} id={first}/>}
  {active&&second&&second!==first&&<RunSnapshot key={second+":"+refresh} c={c} id={second}/>}
 </>;
}

function RunSnapshot({c,id}:{c:AuthoringConnection;id:string}){
 const [practice,inspect]=useState(false);
 const [snapshot,loaded]=useState<Detail>(),[error,fail]=useState("");
 useEffect(()=>{
  const ctrl=new AbortController();
  void monitoringSnapshot(c,id,ctrl.signal).then(d=>{
   if(!ctrl.signal.aborted)loaded(d);
  }).catch(e=>{if(!ctrl.signal.aborted)fail(errorText(e));});
  return ()=>ctrl.abort();
 },[c.token,c.team.id,id]);
 if(error)return <p role="alert">{error}</p>;
 if(!snapshot)return <p role="status">Загрузка показателей…</p>;
 return <article className="ec-actual">
  <small>Данные запуска на {new Date(snapshot.instance.updatedAt).toLocaleString("ru-RU")}</small>
  <Actual d={snapshot}/>
  <p>Правила запуска · {snapshot.practiceVersion??0} · Последняя версия команды · {snapshot.latestPracticeVersion??"нет данных"}</p>
  {snapshot.practiceVersion!=null&&<details onToggle={e=>inspect(e.currentTarget.open)}>
    <summary>Настройки этого запуска · версия {snapshot.practiceVersion}</summary>
    {practice&&<RunPractice connection={c} version={snapshot.practiceVersion}/>}
  </details>}
  <Explain work={snapshot.work.filter(w=>["AGENT","HUMAN"].includes(w.kind)||["sandbox.test","artifact.validate","artifact.accept","stage.register"].includes(w.operation))}/>
 </article>;
}
