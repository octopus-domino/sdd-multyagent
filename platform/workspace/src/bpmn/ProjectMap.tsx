import {useEffect,useRef,useState} from "react";
import type {Detail} from "./runtime-api";
import {glossary,type Graph,type Vertex} from "./project-graph";
import {ObjectCard,Readable,Reference,stage,status,Revision} from "./GraphReader";
import {artifactNames} from "./RuntimeRoute";
import {artifactStates} from "./StoryContextPanel";
import {stageProgress} from "./runtime-work";
import type {Issue} from "./decision-model";
import {ArchitectureModel} from "./ArchitectureModel";
import {modelFile} from "./architecture-model";

const modes=["Карта","Трассировка","Архитектура","Влияние изменений","Вопросы и решения","Глоссарий"] as const;
type Mode=typeof modes[number];
type Props={detail:Detail;graph:Graph;focus?:string;setFocus:(key:string)=>void};
export function ProjectMap({detail,graph,focus,setFocus}:Props){
 const [mode,modeTo]=useState<Mode>("Карта");
 const [query,search]=useState("");
 const [zoom,scale]=useState(1);
 const [folded,fold]=useState(()=>new Set([...graph.latest.keys()].slice(1)));
 const [versions,version]=useState<Record<string,string>>({});
 const area=useRef<HTMLDivElement>(null);
 const drag=useRef<{x:number;y:number;left:number;top:number}|null>(null);
 const chosen=graph.vertices.get(focus??"")??graph.current[0];
 const stages=stageProgress(detail);
 const [order,reorder]=useState<string[]>([]);
 const types=[...new Set([...order,...stages.map(s=>s.type),...graph.latest.keys()])];
 const moving=useRef<string|null>(null);
 function move(type:string,to:number){
  const next=types.filter(t=>t!==type);
  next.splice(to,0,type);
  reorder(next);
 }
 const term=query.trim().toLowerCase();
 const matches=(v:Vertex)=>[v.node.id,v.node.title,v.node.statement,stage(v)].some(t=>t.toLowerCase().includes(term));
 function pick(v:Vertex){
  setFocus(v.key);
  version(prev=>({...prev,[v.view.revision.type]:v.view.revision.id}));
  fold(prev=>{const next=new Set(prev);next.delete(v.view.revision.type);return next;});
 }
 useEffect(()=>{
  if(!focus||mode!=="Карта")return;
  const item=graph.vertices.get(focus);
  if(!item)return;
  pick(item);
  requestAnimationFrame(()=>area.current?.querySelector('[aria-current=true]')?.scrollIntoView({block:"nearest",inline:"nearest"}));
 },[focus,mode]);
 const link=(v:Vertex)=><button type="button" className="kg-leaf" key={v.key} data-state={v.view.status} aria-current={chosen?.key===v.key} title={v.node.id+" · "+v.node.statement.slice(0,200)} onClick={()=>pick(v)}>
  <strong>{v.node.title}</strong><small>{mode!=="Карта"&&stage(v)+" · "}v{v.view.revision.version} · {status(v)}</small>
 </button>;
 const snapshot=(type:string)=>graph.snapshots.get(versions[type])??graph.latest.get(type);
 const selector=(type:string)=>{
  const list=[...graph.snapshots.values()].filter(s=>s.view.revision.type===type).sort((a,b)=>b.view.revision.version-a.view.revision.version);
  return list.length>0&&<select aria-label={"Версия · "+(artifactNames[type]??type)} value={snapshot(type)?.view.revision.id} onChange={e=>{
   const id=e.target.value;version({...versions,[type]:id});const item=graph.snapshots.get(id)?.items[0];if(item)pick(item);
  }}>{list.map(({view:v})=><option key={v.revision.id} value={v.revision.id}>v{v.revision.version} · {v.status==="PUBLISHED"?"Принято":artifactStates[v.status]??v.status}</option>)}</select>;
 };
 const paths=(reverse:boolean)=>{
  if(!chosen)return null;
  const rows=graph.walk([chosen.key],reverse).slice(1);
  return <section><h4>{reverse?"Зависимые объекты":"Основания"} · {rows.length}</h4>
   {!rows.length&&<p>Нет подтверждённых связей в этом направлении.</p>}
   {rows.map(({item,distance})=><div key={item.key} className="kg-step"><small>{distance===1?"Прямая связь":"Через "+(distance-1)+" промежуточных звеньев"}</small>{link(item)}</div>)}
  </section>;
 };
 const arch=snapshot("architecture-model")?.doc?.files[modelFile];
 return <section className="panel kg">
  <div className="kg-bar"><h2>Карта проекта</h2><small>Объекты · {graph.current.length}　 Редакции · {graph.snapshots.size}</small></div>
  <div className="kg-bar">{modes.map(m=><button type="button" key={m} aria-pressed={mode===m} onClick={()=>modeTo(m)}>{m}</button>)}</div>
  {mode==="Карта"&&<div className="kg-bar">
   <input type="search" placeholder="Название, текст или ID" aria-label="Найти объект" value={query} onChange={e=>search(e.target.value)}/>
   <button onClick={()=>fold(new Set())}>Раскрыть всё</button><button onClick={()=>fold(new Set(types))}>Свернуть всё</button>
   {order.length>0&&<button onClick={()=>reorder([])}>Порядок BPMN</button>}
   <button aria-label="Уменьшить" disabled={zoom<=.6} onClick={()=>scale(zoom-.2)}>−</button>
   <button title="Исходный масштаб" onClick={()=>scale(1)}>{Math.round(zoom*100)}%</button>
   <button aria-label="Увеличить" disabled={zoom>=1.6} onClick={()=>scale(zoom+.2)}>＋</button>
  </div>}
  {mode==="Архитектура"?<>{selector("architecture-model")}{arch?<ArchitectureModel raw={arch}/>:<p>Модель ещё не сформирована в этой редакции.</p>}</>:
  mode==="Вопросы и решения"?<Decisions graph={graph} detail={detail}/>:
  mode==="Глоссарий"?<Glossary graph={graph}/>:<div className="kg-grid">
   {mode==="Карта"?<div className="kg-canvas" ref={area} onPointerDown={e=>{
    if(e.pointerType!=="mouse"||e.button!==0||(e.target as HTMLElement).closest("button,select,input"))return;
    const el=e.currentTarget;el.setPointerCapture(e.pointerId);
    drag.current={x:e.clientX,y:e.clientY,left:el.scrollLeft,top:el.scrollTop};
   }} onLostPointerCapture={()=>drag.current=null} onPointerMove={e=>{
    const d=drag.current;if(d){e.currentTarget.scrollLeft=d.left+d.x-e.clientX;e.currentTarget.scrollTop=d.top+d.y-e.clientY;}
   }}>
    <div className="kg-tree" style={{zoom}}>
     <div className="kg-root">{detail.instance.storyTitle||"Проект"}<small>{types.length} этапов</small></div>
     <div className="kg-branches">{types.map(type=>{
      const s=snapshot(type),items=s?.items.filter(matches)??[];
      if(term&&!items.length)return null;
      const collapsed=!term&&folded.has(type);
      return <div key={type} className="kg-branch" data-state={s?.view.status}>
       <div className="kg-stage" onDragOver={e=>{if(moving.current)e.preventDefault()}} onDrop={e=>{
         e.preventDefault();if(moving.current)move(moving.current,types.indexOf(type));moving.current=null;
        }}>
        <button className="kg-grip" draggable onDragStart={e=>{moving.current=type;e.dataTransfer.setData("text/plain",type)}}
         onDragEnd={()=>moving.current=null} title="Перетащите ветку или нажмите ↑ и ↓. Порядок процесса сохранится."
         aria-label={"Переместить ветку "+(artifactNames[type]??type)} onKeyDown={e=>{
          if(!["ArrowUp","ArrowDown"].includes(e.key))return;
          e.preventDefault();move(type,Math.max(0,types.indexOf(type)+(e.key==="ArrowUp"?-1:1)));
         }}>⠿</button>
        <button aria-expanded={!collapsed} disabled={!s} onClick={()=>{const next=new Set(folded);if(collapsed)next.delete(type);else next.add(type);fold(next)}}>
         {s&&(collapsed?"▸ ":"▾ ")}{artifactNames[type]??type} · {items.length}
        </button>
        {s?selector(type):<small>{stages.find(x=>x.type===type)?.state??"Запланировано"}</small>}
       </div>
       {!collapsed&&s&&<div className="kg-leaves">{items.map(link)}{!s.doc&&<small>Текст редакции недоступен</small>}</div>}
      </div>;
     })}{term&&!types.some(t=>snapshot(t)?.items.some(matches))&&<p>Совпадений в выбранных редакциях нет.</p>}</div>
    </div>
   </div>:<div className="kg-paths">
    <label>Исходный объект<select value={chosen?.key??""} onChange={e=>pick(graph.vertices.get(e.target.value)!)}>
     {chosen&&!graph.active.has(chosen.key)&&<option value={chosen.key}>{chosen.node.title} · v{chosen.view.revision.version}</option>}
     {graph.current.map(v=><option key={v.key} value={v.key}>{stage(v)} · {v.node.title}</option>)}
    </select></label>
    {mode==="Трассировка"?paths(false):<p>Эти объекты стоит проверить при изменении выбранного пункта. Учитываются явные связи текущих редакций. Статусы сохраняются.</p>}
    {paths(true)}
   </div>}
   {chosen?<aside><div className="kg-bar"><button onClick={()=>modeTo("Трассировка")}>Проследить связи</button><button onClick={()=>modeTo("Влияние изменений")}>Оценить влияние</button></div><ObjectCard item={chosen}/></aside>:<p>Объекты появятся после первой редакции.</p>}
  </div>}
 </section>;
}

function Decisions({graph,detail}:Pick<Props,"graph"|"detail">){
 const open=detail.work.filter(w=>w.operation==="collective.plan"&&w.state==="COMPLETE").reverse();
 return <><h3>Открытые вопросы и ошибки</h3>
  {[...graph.latest.values()].map(({view,items})=>{
   const r=view.revision;
   const plan=open.find(w=>(w.result._sdd as {producerTaskId?:string})?.producerTaskId===r.sourceTaskId);
   const meta=plan?.result._sdd as {decisions?:Issue[];issues?:Issue[]}|undefined;
   const questions=plan?.result.reviewAction==="HUMAN"&&!["ACCEPTED","PUBLISHED"].includes(view.status)?meta?.decisions??meta?.issues?.filter(i=>["BLOCKER","QUESTION"].includes(i.severity))??[]:[];
   const missing=items.filter(v=>graph.broken.has(v.key));
   return <div key={r.id}>
    {["VALIDATION_FAILED","STALE","REJECTED"].includes(view.status)&&<p className="notice error">{artifactNames[r.type]} · {artifactStates[view.status]}</p>}
    {missing.map(v=><p key={v.key}>{v.node.title} · проверьте ссылки {graph.broken.get(v.key)?.join(", ")}</p>)}
    {questions.map(i=><article key={i.sourceTaskId+i.id}><strong>{artifactNames[r.type]} · {graph.resolve(i.target,r.id)?.node.title??"Документ"}</strong><Revision.Provider value={r.id}><Readable content={i.observation}/></Revision.Provider></article>)}
   </div>;
  })}
  <h3>Ответы участников · {detail.passport?.replies?.length??0}</h3>
  {detail.passport?.replies?.map(r=><article key={r.taskId}><strong>{artifactNames[r.type]} · {r.actor}</strong><Revision.Provider value={[...graph.snapshots.values()].find(s=>s.view.revision.type===r.type&&s.view.revision.sha256===r.artifactSha256)?.view.revision.id??"unresolved"}><Readable content={r.answer}/></Revision.Provider></article>)}
 </>;
}

function Glossary({graph}:{graph:Graph}){
 const [query,search]=useState("");
 const terms=[...glossary(graph)].sort(([a],[b])=>a.localeCompare(b,"ru"));
 const matches=(s:string)=>s.toLowerCase().includes(query.trim().toLowerCase());
 return <>
  <h3>Термины из текущих редакций</h3>
  <input type="search" aria-label="Поиск по глоссарию" value={query} onChange={e=>search(e.target.value)} placeholder="Сокращение, название или ID"/>
  <p>Проверьте сокращения без расшифровки и разные определения одного термина. Для известных сокращений без определения показана общая справка.</p>
  {terms.filter(([name,value])=>matches(name)||[...value.definitions].some(matches)).map(([name,value])=>
   <details key={name}><summary><strong>{name}</strong> · {[...value.definitions].join(" / ")||"Нужна расшифровка"} {value.definitions.size>1&&" · Разные определения"} · {value.items.size}</summary>
    {[...value.items].map(v=><div key={v.key}><Reference item={v}/> · {stage(v)}</div>)}
   </details>)}
  <h3>Указатель объектов</h3>
  {graph.current.filter(v=>matches(v.node.id)||matches(v.node.title)).map(v=><div key={v.key}><Reference item={v}/> · {v.node.id} · {stage(v)}</div>)}
 </>;
}
