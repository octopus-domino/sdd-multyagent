import {diagramMode} from "./diagrams";
import {ModelWorkspace,ModelBody} from "./ModelWorkspace";
import {GraphOrbit} from "./GraphOrbit";
import {useEffect,useMemo,useState} from "react";
import type {AuthoringConnection} from "./authoring-api";
import {productGraph,type Identity} from "./runtime-api";
import {delta,indexGraph,impact,relations,type Frame,type Patch,type Vertex,type Edge} from "./product-network";
import {ApiFailure,errorText} from "../api";
import "./product-network.css";

function download(f:Frame){
 const url=URL.createObjectURL(new Blob([JSON.stringify({...f,pending:[]},null,2)],{type:"application/json"}));
 const a=document.createElement("a");a.href=url;a.download="product-v"+f.version+".json";a.click();
 setTimeout(()=>URL.revokeObjectURL(url),2000);
}
function Body({n}:{n:Vertex}){
 if(n.source==="Model"||diagramMode(n.body))return <ModelBody n={n}/>;
 let text=n.body;
 if(n.kind!=="NOTE"&&n.kind!=="FILE")try{text=JSON.stringify(JSON.parse(text),null,2);}catch{/* plain text */}
 return <pre>{text}</pre>;
}
function Neighbors({edges,nodes,select,inbound}:{edges:Edge[];nodes:Map<string,Vertex>;select:(k:string)=>void;inbound:boolean}){
 const [limit,more]=useState(7);
 return <div>{edges.slice(0,limit).map((e,i)=><button key={i} disabled={!nodes.has(e.target)} onClick={()=>select(e.target)}>
  <small>{inbound?"→ ":""}{relations[e.type]}</small>{nodes.get(e.target)?.title??e.target}</button>)}
  {!edges.length&&<small>Связей нет</small>}
  {edges.length>limit&&<button onClick={()=>more(limit+10)}>Ещё {edges.length-limit}</button>}</div>;
}
function Proposal({patch,f}:{patch:Patch;f:Frame}){
 const {nodes,reverse}=indexGraph(f);
 const paths=new Set(patch.paths);
 const roots=[...f.nodes.filter(n=>paths.has(n.file)).map(n=>n.key),...patch.notes.map(n=>"note:"+n.id)];
 const affected=impact(reverse,roots);
 return <div><b>{patch.ref} · файлов {paths.size} · затронуто объектов {affected.size}</b>
  <p>{[...affected].map(k=>nodes.get(k)?.title??k).join(" · ")}</p>
  {!!paths.size&&<pre>{patch.paths.join("\n")}</pre>}
  {patch.notes.map(n=><article key={n.id}><strong>{n.delete?"Удалить":n.title} · {n.id} {n.share?" · передавать через MCP":""}</strong>
    <div>{n.file}</div>{n.links?.map((e,i)=><div key={i}>{relations[e.type]} → {nodes.get(e.target)?.title??e.target}</div>)}
    <div className="pn-diff">{[nodes.get("note:"+n.id),n].map((v,i)=><div key={i}><b>{i?"После":"До"}</b>
      {v&&!v.delete?<><p>{v.title} · {v.kind??"NOTE"} · {v.file} · MCP {v.share?"да":"нет"}</p>
      {v.links.map((e,j)=><p key={j}>{relations[e.type]} → {nodes.get(e.target)?.title??e.target}</p>)}
      <ModelBody n={v} previous={i?nodes.get("note:"+n.id):undefined}/></>:<p>{i?"Удаление":"Новый объект"}</p>}</div>)}</div>
  </article>)}</div>;
}
function canRefresh(p:Patch){
 return p.notes.length===1&&!!p.notes[0].kind&&p.notes[0].baseVersion!==undefined&&!p.paths.length;
}
const reasons:Record<string,string>={dependency:"изменена зависимость",git:"изменение в Git",missing:"ссылка не найдена",revision:"версия зависимости устарела"};
export default function ProductNetwork({connection,id,actor}:{connection:AuthoringConnection;id:string;actor:Identity}){
 const [f,set]=useState<Frame>(),[before,compare]=useState<Frame>(),[key,pick]=useState(""),[query,search]=useState(""),
 [kind,filter]=useState(""),[only,stale]=useState(false),[limit,more]=useState(30),[error,fail]=useState(""),
 [busy,wait]=useState(false),[proposal,prepare]=useState<Patch>(),[mode,tab]=useState("Граф"),[scope,focus]=useState(false);
 const index=useMemo(()=>f&&indexGraph(f),[f]);
 async function load(at=-1,action?:unknown,diff=false){
   wait(true);fail("");
   try{
    const frame=await productGraph(connection,id,at,action);
    if(diff)compare(frame);
    else{set(frame);prepare(undefined);compare(undefined);focus(false);more(30);}
   }catch(e){fail(e instanceof ApiFailure&&e.status===409?"Версия изменилась. Обновите граф и заново подготовьте изменения.":errorText(e));}
   finally{wait(false);}
 }
 useEffect(()=>{void load();},[id,connection.token,connection.team.id]);
 if(!f||!index)return <div className="panel">{error||"Загрузка графа…"} {error&&<button onClick={()=>load()}>Повторить</button>}</div>;
 const {nodes,reverse}=index;
 const choose=(k:string)=>{pick(k);focus(false);tab("Граф");};
 const current=nodes.get(key)??f.nodes[0];
 const affected=current?impact(reverse,[current.key]):new Set<string>();
 const incoming=current?reverse.get(current.key)??[]:[];
 const latest=f.version===f.history.length;
 const items=f.nodes.filter(n=>(!scope||affected.has(n.key))&&(!only||f.stale[n.key])&&(!kind||n.kind===kind)&&
   (!query||[n.title,n.id,n.body,n.source,n.file].join(" ").toLowerCase().includes(query.toLowerCase())));
 const options=f.history.map(h=><option key={h.version} value={h.version}>v{h.version} · {h.source.split("/").pop()} · {new Date(h.at).toLocaleString("ru")}</option>);
 const flags=(n:Vertex)=>f.stale[n.key]?.map(s=>reasons[s]??s).join(", ")??"Актуально";
 const changes=before?delta(before,f):[];
 return <section className="panel pn">
  <header><div><h2>Знания продукта</h2>Все истории проекта · {f.nodes.length} объектов · требуют проверки {Object.keys(f.stale).length}</div>
   <button disabled={busy} onClick={()=>load()}>Обновить граф</button>
   <button onClick={()=>download(f)}>Экспорт для Obsidian</button></header>
  <p>Принятые версии документов и согласованные заметки. Экспорт JSON преобразуется в Markdown командой <code>vault.py export</code>.</p>
  <div className="pn-tools">{["Модель","Граф","Реестр","Изменения","Согласование"].map(t=><button key={t} aria-pressed={t===mode} onClick={()=>tab(t)}>{t}{t==="Согласование"&&f.pending.length?" · "+f.pending.length:""}</button>)}
   <select aria-label="Версия графа" disabled={busy} value={f.version} onChange={e=>load(+e.target.value===f.history.length?-1:+e.target.value)}><option value={0}>v0 · начало</option>{options}</select>
  </div>
  {error&&<p role="alert">{error}</p>}
  {mode==="Модель"?<ModelWorkspace connection={connection} id={id} key={f.head} f={f} edit={latest&&actor.permissions.includes("projects:manage")} choose={choose}
    submit={p=>{prepare(p);tab("Согласование");}}/>:mode==="Изменения"?<>
   <label>Сравнить текущий срез с версией <select disabled={busy} value={before?.version??""} onChange={e=>load(+e.target.value,undefined,true)}><option disabled value="">Выберите версию</option><option value={0}>v0 · начало</option>{options}</select></label>
   {before&&<p>v{before.version} → v{f.version} · отличий {changes.length}</p>}
   {changes.map(c=><details key={c.key}><summary>{c.state} · {(c.b??c.a)?.title}</summary>
    <div className="pn-diff">{[c.a,c.b].map((n,i)=><div key={i}>{n&&<><b>{i?flags(n):before?.stale[n.key]?.join(", ")??"Актуально"}</b>{n.source==="Model"?<ModelBody n={n} previous={i?c.a:undefined}/>:<Body n={n}/>}<pre>{JSON.stringify({file:n.file,title:n.title,share:n.share,links:n.links},null,2)}</pre></>}</div>)}</div>
   </details>)}
   <h3>История версий</h3>{f.history.slice().reverse().map(h=><p key={h.version}>v{h.version} · {h.source} · {h.actor} · {new Date(h.at).toLocaleString("ru")}</p>)}
  </>:mode==="Согласование"?<>
   {!latest?<button onClick={()=>load()}>Вернуться к текущей версии</button>:<>
   {actor.permissions.includes("projects:manage")&&<details className="pn-editor">
     <summary>Создать заметку или связать документы разных историй</summary>
     <form key={f.head} onSubmit={e=>{
       e.preventDefault();
       const data=new FormData(e.currentTarget);
       const value=(k:string)=>String(data.get(k)??"").trim();
       if(nodes.has("note:"+value("id"))){fail("ID уже используется. Для редактирования экспортируйте заметку.");return;}
       fail("");prepare({base:f.head,project:f.project,ref:"workspace",paths:[],notes:[{
         id:value("id"),title:value("title"),body:value("body"),file:value("file"),share:data.has("share"),
         links:data.getAll("targets").map(target=>({target:String(target),type:value("relation")}))
       }]});
     }}>
      <label>ID заметки<input required name="id" placeholder="ADR-007" maxLength={80} pattern="[A-Za-z0-9][A-Za-z0-9._\-]*"/></label>
      <label>Название<input required maxLength={200} name="title"/></label>
      <label>Текст Markdown<textarea required rows={5} name="body" maxLength={32000}/></label>
      <label>Путь файла в Git<input name="file" placeholder="src/Calculator.java" maxLength={500}/></label>
      <label>Связь<select name="relation">{Object.entries(relations).map(([v,t])=><option value={v} key={v}>{t}</option>)}</select></label>
      <label>Объекты из историй проекта · Ctrl для нескольких<select multiple name="targets">{f.nodes.map(n=><option key={n.key} value={n.key}>{n.title} · {n.source}</option>)}</select></label>
      <label><input type="checkbox" name="share"/> После согласования разрешить агентам читать текст через MCP в новых запусках</label>
      <button>Предпросмотр заметки</button>
     </form>
   </details>}
   {actor.permissions.includes("projects:manage")&&<label>Загрузить пакет изменений из Markdown или Git (.json)
    <input type="file" accept=".json" onChange={async e=>{
      prepare(undefined);fail("");const file=e.target.files?.[0];if(!file)return;
      try{if(file.size>512000)throw Error();const p=JSON.parse(await file.text());
       if(p.project!==f.project||p.base!==f.head||!Array.isArray(p.notes)||!Array.isArray(p.paths)||typeof p.ref!=="string"||
          !p.notes.every((n:unknown)=>{
           if(!n||typeof n!=="object")return false;
           const note=n as Patch["notes"][number];
           return typeof note.id==="string"&&(note.delete===true?Object.keys(note).length===2:
             typeof note.title==="string"&&typeof note.body==="string"&&typeof note.file==="string"&&
             typeof note.share==="boolean"&&Array.isArray(note.links)&&note.links.every(e=>typeof e?.target==="string"&&Object.hasOwn(relations,e.type)));
          })||!p.paths.every((s:unknown)=>typeof s==="string"))throw Error();
       prepare(p);
      }catch{fail("Нужен пакет vault.py для текущего проекта и версии, до 512 КБ.");}
    }}/></label>}
   {proposal&&<><h3>На согласование уйдёт этот пакет</h3><Proposal patch={proposal} f={f}/><button disabled={busy} onClick={()=>load(-1,{action:"PROPOSE",patch:proposal})}>Передать архитектору</button><button disabled={busy} onClick={()=>prepare(undefined)}>Снять с просмотра</button></>}
   {!f.pending.length&&<p>Нет ожидающих предложений</p>}
   {f.pending.map(p=><article key={p.id}><h3>Предложение · {p.author}</h3><Proposal patch={p.patch} f={f}/>
    {p.base!==f.head&&<p>{canRefresh(p.patch)?"Граф обновился. Проверьте влияние ещё раз. Сервер разрешит приём только при неизменных связях и содержании затронутых объектов.":"Основа устарела. Нужен свежий экспорт."}</p>}
    {actor.permissions.includes("approve:architect")&&p.author!==actor.id&&<>
      <button disabled={busy||p.base!==f.head&&!canRefresh(p.patch)} onClick={()=>load(-1,{action:"APPROVE",id:p.id,reviewedHead:f.head})}>{p.base===f.head?"Принять в граф":"Проверить независимость и принять"}</button>
      <button disabled={busy} onClick={()=>load(-1,{action:"REJECT",id:p.id})}>Отклонить</button></>}
   </article>)}</>}
  </>:<>
   {current&&mode==="Граф"&&<>
    <GraphOrbit frame={f} current={current} nodes={nodes} reverse={reverse} select={choose}/>
    <div className="pn-graph" key={current.key}>
     <aside><h3>Зависят от объекта · {incoming.length}</h3><Neighbors edges={incoming} nodes={nodes} select={choose} inbound/></aside>
     <article><small>{current.kind} · v{current.version}</small><h3>{current.title}</h3><p>{flags(current)}</p>
      <button onClick={()=>{focus(!scope);filter("");stale(false);search("");}}>{scope?"Снять фильтр":"Влияние · "+(affected.size-1)}</button></article>
     <aside><h3>Связи объекта · {current.links.length}</h3><Neighbors edges={current.links} nodes={nodes} select={choose} inbound={false}/></aside>
    </div><details><summary>Содержание · {current.source}</summary><code>{current.key}</code><Body n={current}/></details></>}
   {!current&&<p>Граф заполнится после приёмки первого документа или согласования заметки.</p>}
   <div className="pn-tools"><input placeholder="Поиск по тексту, ID или файлу" value={query} onChange={e=>search(e.target.value)}/>
   <select aria-label="Тип" value={kind} onChange={e=>filter(e.target.value)}><option value="">Все типы</option>{[...new Set(f.nodes.map(n=>n.kind))].sort().map(k=><option key={k}>{k}</option>)}</select>
   <label><input type="checkbox" checked={only} onChange={e=>stale(e.target.checked)}/> Требуют проверки</label>
   {scope&&<button onClick={()=>focus(false)}>Все зависимости ×</button>}Найдено {items.length}</div>
   <table><thead><tr><th>Объект</th><th>Тип</th><th>Источник</th><th>Состояние</th></tr></thead>
    <tbody>{items.slice(0,limit).map(n=><tr key={n.key}><td><button onClick={()=>choose(n.key)}>{n.title}</button></td><td>{n.kind}</td><td title={n.source}>{n.source.split("/").pop()} · v{n.version}</td><td data-stale={!!f.stale[n.key]}>{flags(n)}</td></tr>)}</tbody>
   </table>{limit<items.length&&<button onClick={()=>more(limit+30)}>Показать ещё</button>}
  </>}
 </section>;
}
