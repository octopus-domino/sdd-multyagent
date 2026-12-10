import {useState} from "react";
import type {Template} from "./template-library";
import type {Draft} from "./ProcessDesigner";

const previewSteps:Record<string,string[]>={
 SDD_Overview:["История","ТЗ","Задачи","Проект","PR","Выпуск"],
 SDD_Requirements:["Задача ТЗ","Агент","Ревью","Согласования","Итог"],
 SDD_Approval:["Ревью","Решения","Утверждение"],
 SDD_Decomposition:["ТЗ","Тимлид","Проверка","Задачи"],
 SDD_Design:["ADR","Модель","API","Тесты"],
 SDD_Implementation:["Ветка","Код","PR","Проверки","Приёмка"],
 SDD_Release:["Комплект","Runbook","Ревью"]
};
function Mini({template}:{template:Template}){const steps=previewSteps[template.id]??["Задание","Работа","Ревью","Результат"];const w=260,spacing=(w-20)/steps.length;
 return <svg className="template-mini" viewBox="0 0 280 72" aria-hidden="true"><circle cx="10" cy="28" r="5" fill="#edf8f3" stroke="#528771"/>{steps.map((s,i)=>{const x=20+i*spacing,boxW=spacing-8;return <g key={i}><path d={"M"+(x-5)+" 28H"+x} stroke="#8ba1b2"/><rect x={x} y="14" width={boxW} height="28" rx="4" fill={i%2?"#f1eafe":"#e9f2f7"} stroke={i%2?"#9b86ba":"#7896aa"}/><text x={x+boxW/2} y="56" textAnchor="middle" fontSize="8.5" fill="#40576c">{s}</text></g>;})}<circle cx="269" cy="28" r="5" fill="#eaf0f5" stroke="#4e6476" strokeWidth="2"/></svg>;
}
export function TemplateLibrary({templates,saved,busy,onClone,onOpen,onDelete}:{templates:Template[];saved:Draft[];busy:boolean;onClone:(t:Template)=>void;onOpen:(d:Draft)=>void;onDelete:(id:string)=>void}){
 const [tab,setTab]=useState<"templates"|"drafts">("templates"),[query,setQuery]=useState(""),[category,setCategory]=useState("Основные");
 const q=query.toLocaleLowerCase().trim();
 const filtered=templates.filter(t=>(category==="Все"||t.category===category)&&(!q||(t.name+" "+t.description).toLocaleLowerCase().includes(q)));
 const groups=Array.from(new Set(saved.map(x=>x.groupId??x.id))).map(id=>({id,rows:saved.filter(x=>(x.groupId??x.id)===id)}));
 return <div className="template-library">
 <div className="template-tabs"><button className={tab==="templates"?"active":""} onClick={()=>setTab("templates")}>Готовые шаблоны <span>{templates.length}</span></button><button className={tab==="drafts"?"active":""} onClick={()=>setTab("drafts")}>Мои копии <span>{groups.length}</span></button><input aria-label="Поиск процессов" placeholder="Найти процесс…" value={query} onChange={e=>setQuery(e.target.value)}/></div>
 {tab==="templates"?<>
 <div className="template-filters">{["Основные","Проектирование","Поставка","Каталог","Все"].map(cat=><button key={cat} className={category===cat?"active":""} onClick={()=>setCategory(cat)}>{cat}</button>)}</div>
 <div className="template-grid">{filtered.map(t=><article className={"template-card "+(t.id==="SDD_Overview"?"featured":"")} key={t.id}>
  <div className="template-meta"><span>{t.category}</span><span>Ред. {t.revision}</span></div><h2>{t.name}</h2><Mini template={t}/><p>{t.description}</p><small>{t.tasks} шагов{t.children.length?" · "+t.children.length+" подпроцессов":""}</small><small className="template-status">{t.status}</small><button className="primary" disabled={busy} onClick={()=>onClone(t)}>Создать копию и открыть →</button>
 </article>)}</div>{filtered.length===0&&<p className="muted">Нет подходящих шаблонов.</p>}
 </>:<div className="draft-groups">{groups.filter(g=>g.rows.some(row=>!q||row.name.toLocaleLowerCase().includes(q))).map(g=>{
 const first=g.rows.find(row=>row.templateId==="SDD_Overview")??g.rows.find(row=>!g.rows.some(other=>templates.find(t=>t.id===other.templateId)?.children.includes(row.templateId??"")))??g.rows[0];
 return <article className="panel" key={g.id}><div className="panel-heading"><div><h2>{first.name}</h2><small>{g.rows.length} схем · {first.updatedAt.slice(0,16).replace("T"," ")}</small></div><button className="primary" disabled={busy} onClick={()=>onOpen(first)}>Открыть →</button></div>{g.rows.length>1&&<details><summary>Все подпроцессы ({g.rows.length})</summary>{g.rows.map(row=><div className="draft-row" key={row.id}><span>{row.name}</span><button disabled={busy} onClick={()=>onOpen(row)}>Открыть</button></div>)}</details>}{g.rows.length===1&&<button disabled={busy} onClick={()=>onDelete(first.id)}>Удалить копию</button>}</article>;})}{groups.length===0&&<div className="empty"><h3>Копий пока нет</h3><button onClick={()=>setTab("templates")}>Выбрать готовый шаблон</button></div>}</div>}
 </div>;
}
