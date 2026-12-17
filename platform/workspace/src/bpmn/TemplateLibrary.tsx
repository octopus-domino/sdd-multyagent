import ProcessPreview,{type PreviewSource} from "./ProcessPreview";
import {publications,type Publication} from "./runtime-api";
import {listDrafts,type AuthoringConnection} from "./authoring-api";
import {errorText} from "../api";
import {useEffect,useState} from "react";
import {templates as library,templateNames,type Template} from "./template-library";
import type {Draft} from "./ProcessDesigner";

const previewSteps:Record<string,string[]>={
 SDD_Pilot_Focused_Overview:["История","Проект","Код + JUnit","Тесты","PR","Выпуск"],
 SDD_Pilot_Decisions_Overview:["История","ТЗ","Задачи","Проект","PR","Выпуск"],
 SDD_Overview:["История","ТЗ","Задачи","Проект","PR","Выпуск"],
 SDD_Requirements:["Задача ТЗ","Агент","Ревью","Согласования","Итог"],
 SDD_Approval:["Ревью","Решения","Утверждение"],
 SDD_Decomposition:["ТЗ","Тимлид","Проверка","Задачи"],
 SDD_Design:["ADR","Модель","API","Тесты"],
 SDD_Implementation:["Ветка","Код","PR","Проверки","Приёмка"],
 SDD_Release:["Комплект","Runbook","Ревью"]
};
function Mini({template}:{template:Template}){const steps=previewSteps[template.id];if(!steps)return null;const w=260,spacing=(w-20)/steps.length;
 return <svg className="template-mini" viewBox="0 0 280 72" aria-hidden="true"><circle cx="10" cy="28" r="5" fill="#edf8f3" stroke="#528771"/>{steps.map((s,i)=>{const x=20+i*spacing,boxW=spacing-8;return <g key={i}><path d={"M"+(x-5)+" 28H"+x} stroke="#8ba1b2"/><rect x={x} y="14" width={boxW} height="28" rx="4" fill={i%2?"#f1eafe":"#e9f2f7"} stroke={i%2?"#9b86ba":"#7896aa"}/><text x={x+boxW/2} y="56" textAnchor="middle" fontSize="8.5" fill="#40576c">{s}</text></g>;})}<circle cx="269" cy="28" r="5" fill="#eaf0f5" stroke="#4e6476" strokeWidth="2"/></svg>;
}
export function ReadOnlyLibrary({connection,onClose}:{connection:AuthoringConnection;onClose:()=>void}){
 const [saved,setSaved]=useState<Draft[]>([]),[error,setError]=useState("");
 useEffect(()=>{
  let live=true;
  void listDrafts(connection).then(items=>{if(live)setSaved(items);}).catch(e=>{if(live)setError(errorText(e));});
  return ()=>{live=false;};
 },[connection.team.id,connection.token]);
 return <section className="sdd-modeler"><header className="bpmn-heading">
  <div><h1>Библиотека процессов</h1><p>{connection.team.name} · Только просмотр. Изменять и публиковать схемы может оператор.</p></div>
  <button onClick={onClose}>← Команды</button>
 </header>
 {error&&<p role="alert">{error}</p>}
 <TemplateLibrary templates={library} saved={saved} busy={false} connection={connection}/>
 </section>;
}

export function TemplateLibrary({templates,saved,busy,onClone,onOpen,onDelete,connection,onCopied}:{
 templates:Template[];saved:Draft[];busy:boolean;onClone?:(t:Template)=>void;onOpen?:(d:Draft)=>void;onDelete?:(id:string)=>void;
 connection?:AuthoringConnection;onCopied?:()=>void;
}){
 const [tab,setTab]=useState<"templates"|"drafts"|"published">("templates"),[query,setQuery]=useState(""),[category,setCategory]=useState("Все");
 const [view,setView]=useState<PreviewSource|null>(null),[published,setPublished]=useState<Publication[]|null>(null),[error,setError]=useState("");
 const editable=!connection||connection.team.editable;
 useEffect(()=>{
  if(!connection||tab!=="published")return;
  let live=true;setPublished(null);setError("");
  void publications(connection).then(items=>{if(live)setPublished(items);}).catch(e=>{if(live)setError(errorText(e));});
  return ()=>{live=false;};
 },[tab,connection?.token,connection?.team.id]);
 const match=(...words:string[])=>words.join(" ").toLocaleLowerCase().includes(query.trim().toLocaleLowerCase());
 const filtered=templates.filter(t=>(category==="Все"||t.category===category)&&match(t.id,t.name,t.description,t.category,t.status))
  .sort((a,b)=>b.revision-a.revision);
 const groups=Array.from(new Set(saved.map(x=>x.groupId??x.id))).map(id=>({id,rows:saved.filter(x=>(x.groupId??x.id)===id)}))
  .filter(g=>g.rows.some(row=>match(row.name,row.templateId??"")));
 function pubName(p:Publication){
  const key=p.sourceMembers.find(m=>m.draftId===p.draftId)?.key;
  return (key&&templateNames[key])||saved.find(d=>d.id===p.draftId)?.name||"Пользовательская схема";
 }
 const hits=published?.filter(p=>match(pubName(p),p.id,p.author));
 return <div className="template-library">
 {view&&<ProcessPreview connection={connection} source={view} onClose={copied=>{setView(null);if(copied){onCopied?.();setQuery("");setTab("drafts");}}}/>}
 <div className="template-tabs">
  <button className={tab==="templates"?"active":""} onClick={()=>{setQuery("");setTab("templates");}}>Готовые шаблоны <span>{templates.length}</span></button>
  {connection&&<button className={tab==="published"?"active":""} onClick={()=>{setQuery("");setTab("published");}}>Опубликованные</button>}
  <button className={tab==="drafts"?"active":""} onClick={()=>{setQuery("");setTab("drafts");}}>{connection?"Черновики команды":"Мои копии"} <span>{new Set(saved.map(x=>x.groupId??x.id)).size}</span></button>
  <input aria-label="Поиск процессов" placeholder="Найти процесс…" value={query} onChange={e=>{setQuery(e.target.value);setCategory("Все");}}/>
 </div>
 {tab==="templates"&&<>
  <div className="template-filters">{["Все",...new Set(templates.map(t=>t.category))].map(cat=><button key={cat} className={category===cat?"active":""} onClick={()=>setCategory(cat)}>{cat}</button>)}</div>
  <div className="template-grid">{filtered.map(t=><article className="template-card" key={t.id}>
   <div className="template-meta"><span>{t.category}</span><span>Ред. {t.revision}</span></div>
   <h2>{t.name}</h2><Mini template={t}/><p>{t.description}</p>
   <small>{t.tasks} шагов{t.children.length?" · "+t.children.length+" подпроцессов":""}</small>
   <small className="template-status">{t.status}</small>
   <button disabled={busy} onClick={()=>setView({template:t.id})}>Посмотреть схему</button>
   {editable&&onClone&&<button className="primary" disabled={busy} onClick={()=>onClone(t)}>Создать копию и открыть →</button>}
  </article>)}</div>
  {!filtered.length&&<p>Нет подходящих шаблонов.</p>}
 </>}
 {tab==="published"&&<div className="draft-groups">
  {error?<p role="alert">{error}</p>:!hits?<p>Загружаем публикации…</p>:!hits.length?<p>Публикации не найдены.</p>:hits.map(p=>
   <article className="panel" key={p.id}><div className="panel-heading"><div><h2>{pubName(p)}</h2>
    <small>{new Date(p.createdAt).toLocaleString("ru-RU")} · {p.author} · {p.id.slice(0,8)}</small></div>
    <button onClick={()=>setView({publication:p})}>Посмотреть схему</button>
   </div></article>)}
 </div>}
 {tab==="drafts"&&<div className="draft-groups">{groups.map(g=>{
  const first=g.rows.find(row=>row.id===g.id)??g.rows[0];
  const open=(row:Draft)=>editable&&onOpen?onOpen(row):setView({draft:row,group:g.rows});
  return <article className="panel" key={g.id}><div className="panel-heading"><div><h2>{first.name}</h2>
   <small>{g.rows.length} схем · {first.updatedAt.slice(0,16).replace("T"," ")}</small></div>
   <button className="primary" disabled={busy} onClick={()=>open(first)}>{editable?"Редактировать":"Посмотреть схему"}</button></div>
   {g.rows.length>1&&<details><summary>Все подпроцессы ({g.rows.length})</summary>{g.rows.map(row=>
    <div className="draft-row" key={row.id}><span>{row.name}</span><button disabled={busy} onClick={()=>open(row)}>Открыть</button></div>)}</details>}
   {editable&&onDelete&&<button disabled={busy} onClick={()=>onDelete(first.id)}>Удалить копию</button>}</article>;
 })}{!groups.length&&<p>Черновики не найдены.</p>}</div>}
 </div>;
}
