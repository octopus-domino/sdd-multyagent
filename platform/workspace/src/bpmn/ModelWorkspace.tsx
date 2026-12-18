import {DiagramStudio,DiagramPreview} from "./DiagramStudio";
import {diagramMode} from "./diagrams";
import {ModelReport} from "./ModelReport";
import {decode,vertexFacts,finiteRule} from "./formal";
import {FactTable} from "./FormalView";
import {RuleRunner} from "./RuleRunner";
import type {AuthoringConnection} from "./authoring-api";
import {useMemo,useState} from "react";
import {type Frame,type Patch,type Vertex,type Note,indexGraph,impact} from "./product-network";
import {documentText,kinds,spec,statement,trace,save} from "./model";
import {ModelEditor} from "./ModelEditor";

export function ModelBody({n,previous}:{n:Pick<Note,"kind"|"body">;previous?:Pick<Note,"kind"|"body">}){
 if(diagramMode(n.body))return <DiagramPreview n={n}/>;
 if(n.kind==="PROCESS"){
  try{
   const graph=JSON.parse(n.body) as {nodes:{id:string;type:string;name:string}[];flows:{id:string;name:string;source:string;target:string}[]};
   const names=new Map(graph.nodes.map(row=>[row.id,row.name||row.id]));
   return <div className="model-scroll"><table><thead><tr><th>Шаг</th><th>Тип</th><th>Переходы</th></tr></thead>
    <tbody>{graph.nodes.map(row=><tr key={row.id}><td>{names.get(row.id)}</td><td>{row.type}</td>
     <td>{graph.flows.filter(e=>e.source===row.id).map(e=><div key={e.id}>{e.name} → {names.get(e.target)}</div>)}</td></tr>)}</tbody></table>
    {previous&&previous.body!==n.body&&<details><summary>Предыдущая версия</summary><ModelBody n={previous}/></details>}</div>;
  }catch{return <pre>{n.body}</pre>;}
 }
 const s=spec(n),old=previous&&spec(previous);
 const facts=decode(n.kind??"",n.body);
 if(facts)return <FactTable kind={n.kind!} facts={facts} prior={previous&&decode(previous.kind??"",previous.body)}/>;
 if(!s)return <pre>{n.body}</pre>;
 const prior=new Map(old?.rows.map(r=>[JSON.stringify(r.slice(0,-1)),r.at(-1)]));
 return <div className="model-scroll">
  {s.initial&&<p>Начальное состояние · <strong>{s.initial}</strong></p>}
  <table><thead><tr>{[...s.fields,s.initial?"Переход в":"Результат"].map((x,i)=><th key={i}>{x}</th>)}</tr></thead>
  <tbody>{s.rows.map((r,i)=>{
   const before=prior.get(JSON.stringify(r.slice(0,-1))),change=!!old&&before!==r.at(-1);
   return <tr key={i} data-change={change}>{r.map((v,j)=><td key={j}>{change&&j===r.length-1&&(before?<><del>{before}</del> → </>:"+ ")}{v}</td>)}</tr>;
  })}</tbody></table>
  <details><summary>Контрольные примеры · {s.examples.length}</summary>{s.examples.map((r,i)=><p key={i}>{r.join(" → ")}</p>)}</details>
 </div>;
}

function executable(n:Vertex){
 if(n.source==="Model")return spec(n);
 const rule=n.kind==="CRITERION"&&finiteRule(statement(n));
 return rule?spec(rule):undefined;
}
export function ModelWorkspace({f,edit,submit,choose,connection,id}:{connection:AuthoringConnection;id:string;f:Frame;edit:boolean;submit:(p:Patch)=>void;choose:(key:string)=>void}){
 const [draft,open]=useState<Vertex|null>(),[filter,pick]=useState(""),[query,search]=useState(""),[error,fail]=useState("");
 const [limit,more]=useState(25),[gaps,only]=useState(false);
 const {nodes,reverse}=useMemo(()=>indexGraph(f),[f]);
 const uncovered=useMemo(()=>new Set(trace(f).filter(r=>!r.tests.length).map(r=>r.n.key)),[f]);
 const items=f.nodes.filter(n=>n.kind!=="FILE"&&!diagramMode(n.body)&&(!gaps||uncovered.has(n.key)));
 const shown=items.filter(n=>(!filter||filter===n.kind)&&(n.id+" "+n.title).toLowerCase().includes(query.toLowerCase()));
 function exportDoc(full:boolean){
  try{save(documentText(f,full),(full?"product":"requirements")+"-v"+f.version+".md");fail("");}catch(e){fail((e as Error).message);}
 }
 if(draft!==undefined&&edit)return <ModelEditor f={f} n={draft??undefined} submit={submit} cancel={()=>open(undefined)}/>;
 return <>
  <div className="pn-tools">{edit&&<button onClick={()=>open(null)}>Добавить элемент</button>}
   <button onClick={()=>exportDoc(false)}>Скачать ТЗ</button><button onClick={()=>exportDoc(true)}>Полная спецификация</button>
  </div>
  <DiagramStudio connection={connection} id={id} f={f} edit={edit} submit={submit}/>
  <ModelReport f={f} id={id} connection={connection} choose={choose}/>
  {error&&<p role="alert">{error}</p>}
  <div className="pn-tools">
   <input aria-label="Поиск элемента" placeholder="Название или ID" value={query} onChange={e=>search(e.target.value)}/>
   <select aria-label="Тип элемента" value={filter} onChange={e=>pick(e.target.value)}><option value="">Все типы</option>
    {[...new Set(f.nodes.map(n=>n.kind))].filter(k=>k!=="FILE").map(k=><option key={k} value={k}>{kinds[k]??k}</option>)}</select>
   <label><input type="checkbox" checked={gaps} onChange={e=>only(e.target.checked)}/> Без связи с проверкой · {uncovered.size}</label>
  </div>
  <p>С формальными полями или правилами · {items.filter(n=>!!vertexFacts(n)||!!executable(n)).length} из {items.length}. Остальные формулировки сохранены в исходном виде.</p>
  {!shown.length&&<p>В этом срезе нет элементов. Принятые документы появятся здесь автоматически.</p>}
  {shown.slice(0,limit).map(n=><details key={n.key} className="model-item">
   <summary data-stale={!!f.stale[n.key]}><strong>{n.title}</strong> · {n.id} · {kinds[n.kind]??n.kind} · v{n.version}{f.stale[n.key]?" · пересмотреть":""}</summary>
   <div className="pn-tools"><button onClick={()=>choose(n.key)}>Открыть на графе</button>
    {edit&&n.source==="Model"&&<button onClick={()=>open(n)}>Изменить</button>}</div>
   {n.source==="Model"?<ModelBody n={n}/>:executable(n)?<ModelBody n={finiteRule(statement(n))!}/>:vertexFacts(n)?<FactTable kind={n.kind} facts={vertexFacts(n)!}/>:<pre>{statement(n)}</pre>}
   {executable(n)&&<RuleRunner connection={connection} id={id} f={f} n={n} s={executable(n)!}/>}
   <ImpactList root={n.key} nodes={nodes} reverse={reverse}/>
  </details>)}
  {shown.length>limit&&<button onClick={()=>more(limit+25)}>Показать ещё</button>}
 </>;
}

function ImpactList({root,reverse,nodes}:{root:string;reverse:ReturnType<typeof indexGraph>["reverse"];nodes:Map<string,Vertex>}){
 const [expanded,toggle]=useState(false);
 return <details onToggle={e=>toggle(e.currentTarget.open)}>
  <summary>На что повлияет изменение</summary>
  {expanded&&<p>{[...impact(reverse,[root])].slice(1).map(k=>nodes.get(k)?.title??k).join(" · ")||"Нет зависимых объектов"}</p>}
 </details>;
}
