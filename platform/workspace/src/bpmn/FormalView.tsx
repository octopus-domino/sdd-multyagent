import {Names,Readable} from "./GraphReader";
import {roles,artifactNames} from "./RuntimeRoute";
import {planRows,planCoverage} from "./formal";
import {RulePreview} from "./DiagramStudio";
import {useState} from "react";
import {spec} from "./model";
import {apiChanges,finiteRule,decode,encodeFacts,fields,modelRows,options,affected,difference,type Facts} from "./formal";
import type {ArtifactDocument,ArtifactNode} from "./artifact-document";
import "./formal.css";

export function FactInputs({kind,initial,update,disabled}:{kind:string;initial?:Facts;update?:(f:Facts)=>void;disabled?:boolean}){
 const render=(k:string)=>{
  const attrs={name:"fact-"+k,disabled,required:true,...(update?{value:initial?.[k]??"",onChange:(e:{target:{value:string}})=>update({...initial,[k]:e.target.value})}:{defaultValue:initial?.[k]??""})};
  return options[k]?<select {...attrs}><option disabled value="">Выберите</option>{options[k].map(v=><option key={v} value={v}>{v==="true"?"Да":v==="false"?"Нет":v}</option>)}</select>:
    <input {...attrs} maxLength={480} placeholder={["request","response"].includes(k)?"Имя сущности или -":k==="path"?"/resource":k==="status"?"200":undefined}/>;
 };
 return <div className="fact-fields">{Object.entries(fields(kind)).map(([k,label])=><label key={k}>{label}{render(k)}</label>)}</div>;
}

export function EditStatement({n,disabled,update}:{n:ArtifactNode;disabled?:boolean;update:(v:string)=>void}){
 const facts=decode(n.kind,n.statement);
 if(facts)return <FactInputs kind={n.kind} initial={facts} disabled={disabled} update={v=>update(encodeFacts(n.kind,v))}/>;
 return <><label>Формулировка<textarea rows={4} disabled={disabled} value={n.statement} onChange={e=>update(e.target.value)}/></label>
 {!n.statement&&Object.keys(fields(n.kind)).length>0&&<button type="button" disabled={disabled} onClick={()=>update(encodeFacts(n.kind,{}))}>Заполнить по полям</button>}</>;
}

export function FactTable({kind,facts,prior}:{kind:string;facts:Facts;prior?:Facts}){
 return <table className="formal-table"><tbody>{Object.entries(fields(kind)).map(([k,label])=>
 <tr key={k}><th scope="row">{label}</th><td>{prior&&prior[k]!==facts[k]&&<del>{prior[k]} → </del>}{facts[k]||"—"}</td></tr>)}</tbody></table>;
}

const headers:Record<string,string>={
 requirements:"Требования и критерии", "implementation-plan":"Работы и зависимости",architecture:"Решения и последствия",
 "architecture-model":"Компоненты и границы",api:"Операции и контракты","test-plan":"Сценарии и покрытие",
 "contract-tests":"Проверки контрактов",code:"Реализация по компонентам","automated-tests":"Автотесты и сценарии",
 deployment:"Поставка и откат",runbook:"Сигналы и действия"
};
function WorkPlan({doc}:{doc:ArtifactDocument}){
 const [query,filter]=useState(""),[coverage,toggle]=useState(false);
 const rows=planRows(doc,roles,artifactNames,query);
 const grouped=planCoverage(rows);
 const missing=rows.filter(r=>!r.links.length);
 return <section className="work-plan" aria-label="План работ">
  <div className="plan-toolbar">
   <div role="group" aria-label="Вид плана">
    <button type="button" aria-pressed={!coverage} onClick={()=>toggle(false)}>Задачи · {rows.length}</button>
    <button type="button" aria-pressed={coverage} onClick={()=>toggle(true)}>По требованиям</button>
   </div>
   <input type="search" value={query} onChange={e=>filter(e.target.value)} aria-label="Поиск по задачам" placeholder="Задача, роль или результат"/>
  </div>
  {!rows.length?<p role="status">Ничего не найдено. <button type="button" onClick={()=>filter("")}>Сбросить поиск</button></p>:coverage?
   <div className="plan-links">
    {grouped.map(([id,tasks])=><div key={id}><strong><Names ids={[id]}/></strong>
     <ul>{tasks.map(({n,owner})=><li key={n.id}>{n.title} <span>· {owner}</span></li>)}</ul></div>)}
    {!!missing.length&&<div><strong>Без ссылок на требования</strong><ul>{missing.map(({n})=><li key={n.id}>{n.title}</li>)}</ul></div>}
   </div>:
   <div className="plan-list">
    <div className="plan-grid plan-head" aria-hidden="true"><span>Задача</span><span>Ответственный</span><span>Ожидаемый результат</span></div>
    {rows.map(({n,owner,area,parts,links})=><details key={n.id} className="plan-item">
     <summary className="plan-grid"><strong>{n.title}</strong><span className="plan-owner">{owner}</span>
      <span>{parts?.result||"Открыть описание задачи"}</span></summary>
     <dl>
      {area&&<><dt>Этап</dt><dd>{area}</dd></>}
      {parts?<><dt>Что сделать</dt><dd><Readable content={parts.action}/></dd>
       <dt>Что понадобится</dt><dd><Readable content={parts.dependency}/></dd>
       <dt>Как проверить</dt><dd><Readable content={parts.check}/></dd></>:<><dt>Описание</dt><dd><Readable content={n.statement}/></dd></>}
      {!!links.length&&<><dt>Связанные требования</dt><dd><Names ids={links}/></dd></>}
     </dl>
    </details>)}
   </div>}
 </section>;
}
export function StageModel({doc}:{doc:ArtifactDocument}){
 if(doc.stepId==="implementation-plan"&&doc.nodes.length&&doc.nodes.every(n=>n.kind==="TASK"))return <WorkPlan doc={doc}/>;
 return <ObjectView doc={doc}/>;
}
function ObjectView({doc}:{doc:ArtifactDocument}){
 const [id,pick]=useState(""),[query,filter]=useState("");
 const rows=modelRows(doc),byId=new Map(rows.map(r=>[r.n.id,r]));
 const visible=rows.filter(({n})=>[n.id,n.title,n.kind,n.statement,n.file??"",...n.links].join(" ").toLowerCase().includes(query.trim().toLowerCase()));
 const selected=visible.find(r=>r.n.id===id)??visible[0];
 function choose(key:string){filter("");pick(key);}
 function ref(key:string){
  const item=byId.get(key);
  return item?<button type="button" key={key} onClick={()=>choose(key)}>{item.n.title}</button>:<span key={key}><Names ids={[key]}/></span>;
 }
 const rule=selected?.n.kind==="CRITERION"?finiteRule(selected.n.statement):undefined;
 const finite=rule&&spec(rule);
 if(!rows.length)return null;
 return <section className="formal">
  <header><div><h3>{headers[doc.stepId]??"Результаты проверки и риски"}</h3>
   <small>По полям · {rows.filter(r=>!!r.parts).length} из {rows.length} · связи в этой редакции</small></div>
   <input type="search" aria-label="Поиск по объектам редакции" placeholder="Объект, связь, файл" value={query} onChange={e=>filter(e.target.value)}/></header>
  {!selected?<p>Нет совпадений</p>:<>
   <div className="formal-flow">
    <div><small>Входы</small>{selected.n.links.length?selected.n.links.map(ref):"—"}</div>
    <div><strong>{selected.n.title}</strong>
     {selected.n.operationId??selected.n.file??roles[String(selected.n.role)]??String(selected.n.role??"")}</div>
    <div><small>Зависимые объекты</small>{selected.incoming.length?selected.incoming.map(ref):"—"}</div>
   </div>
   {finite&&<RulePreview key={selected.n.id} rule={finite} title={selected.n.title}/>}
   {finite?<div className="formal-scroll"><table className="formal-table"><thead><tr>{[...finite.fields,"Результат"].map((k,i)=><th key={i}>{k}</th>)}</tr></thead>
    <tbody>{finite.rows.map((r,i)=><tr key={i}>{r.map((v,j)=><td key={j}>{v}</td>)}</tr>)}</tbody></table></div>:selected.parts?<FactTable kind={selected.n.kind} facts={selected.parts}/>:<details><summary>Исходная формулировка · без разбивки на поля</summary><p>{selected.n.statement}</p></details>}
   <div className="formal-scroll"><table className="formal-table"><thead><tr><th>Объект</th><th>Результат или назначение</th><th>Связи</th></tr></thead>
    <tbody>{visible.map(({n,parts})=><tr key={n.id} data-selected={n.id===selected.n.id}>
     <td><button type="button" aria-pressed={n.id===selected.n.id} onClick={()=>pick(n.id)}>{n.title}</button>{!!n.role&&<small>{roles[String(n.role)]??String(n.role)}</small>}</td>
     <td>{parts?.result??parts?.then??parts?.choice??parts?.responsibility??parts?.action??parts?.check??n.operationId??n.file??(n.statement.startsWith("RULE/1 ")?"Конечное правило":n.statement.slice(0,125)+(n.statement.length>125?"…":""))}</td>
     <td>{n.links.length?<Names ids={n.links}/>:"—"}</td></tr>)}</tbody></table></div>
  </>}
 </section>;
}
export function ChangeTable({before,after,roots}:{before:ArtifactDocument;after:ArtifactDocument;roots:string[]}){
 const rows=after.nodes.flatMap(n=>{
  const old=before.nodes.find(b=>b.id===n.id);
  return old?difference(old,n).map(d=>({...d,id:n.id})):[];
 });
 const oldApi=before.files["openapi.json"],newApi=after.files["openapi.json"];
 const risks=oldApi&&newApi&&oldApi!==newApi?apiChanges(oldApi,newApi):[];
 const linked=affected(before,after,roots);
 return <>{!!risks.length&&<div className="notice"><strong>Проверить совместимость API</strong>{risks.map((r,i)=><p key={i}>{r.area} · {r.change}</p>)}</div>}{!!rows.length&&<div className="formal-scroll"><table className="formal-table"><thead><tr><th>Объект</th><th>Поле</th><th>Было</th><th>Стало</th></tr></thead>
 <tbody>{rows.map(r=><tr key={r.id+r.label}><td>{r.id}</td><td>{r.label}</td><td>{r.from}</td><td>{r.to}</td></tr>)}</tbody></table></div>}
 {!!linked.length&&<p>Зависимые пункты в редакции · {linked.join(", ")}</p>}</>;
}
