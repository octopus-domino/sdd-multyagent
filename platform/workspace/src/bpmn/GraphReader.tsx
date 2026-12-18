import {objectHistory} from "./object-history";
import {decode,fields} from "./formal";
import {createContext,useContext,useEffect,useMemo,useRef,useState,type ReactNode} from "react";
import {SafeMarkdown} from "../Artifacts";
import {artifactNames,roles,opLabel} from "./RuntimeRoute";
import {artifactStates} from "./StoryContextPanel";
import {taskNames,uuidPattern,namedText,affected,glossary,projectGraph,type Graph,type Vertex} from "./project-graph";
import type {Detail} from "./runtime-api";
import {ProjectMap} from "./ProjectMap";
import "./project-map.css";

type Reader={names:ReturnType<typeof taskNames>;terms:ReturnType<typeof glossary>;graph:Graph;canComment:(v:Vertex)=>boolean;comment:(v:Vertex)=>void;request?:{key:string};open:(v:Vertex)=>void;locate:(v:Vertex)=>void};
const Context=createContext<Reader|null>(null);
export function useGraphRemark(raw:string,begin:(id:string)=>void){
 const reader=useContext(Context);
 const request=reader?.request;
 const handled=useRef<typeof request>(undefined);
 useEffect(()=>{
  if(!reader||!request||handled.current===request)return;
  const item=reader.graph.vertices.get(request.key);
  if(!item||!reader.canComment(item)||reader.graph.material.get(item.view.revision.sourceTaskId)!==raw)return;
  handled.current=request;
  begin(item.node.id);
 },[reader,request,raw,begin]);
}
export const Revision=createContext<string|undefined>(undefined);
export const stage=(v:Vertex)=>artifactNames[v.view.revision.type]??v.view.revision.type;
export const status=(v:Vertex)=>artifactStates[v.view.status]??v.view.status;

export function GraphProvider({detail,show,go,actor,review,children}:{detail:Detail;actor?:string;review?:()=>void;show:boolean;go:()=>void;children:ReactNode}){
 const graph=useMemo(()=>projectGraph(detail),[detail]);
 const names=useMemo(()=>taskNames(detail,graph,artifactNames,roles,opLabel),[detail,graph]);
 const terms=useMemo(()=>glossary(graph),[graph]);
 const [stack,setStack]=useState<string[]>([]),[focus,setFocus]=useState<string>();
 const [request,requestRemark]=useState<{key:string}>();
 const canComment=(v:Vertex)=>!!actor&&!!review&&graph.active.has(v.key)&&detail.work.some(w=>
   w.state==="PENDING"&&w.kind==="HUMAN"&&w.assignee===actor&&["human.review","human.decide"].includes(w.operation)&&
   w.inputs.artifact===graph.material.get(v.view.revision.sourceTaskId));
 const comment=(v:Vertex)=>{if(canComment(v)){setStack([]);requestRemark({key:v.key});review?.()}};
 const dialog=useRef<HTMLDialogElement>(null);
 const item=graph.vertices.get(stack.at(-1)??"");
 useEffect(()=>{
  if(item){dialog.current?.showModal();dialog.current?.scrollTo(0,0);}
  else dialog.current?.close();
 },[item]);
 const open=(v:Vertex)=>setStack(old=>old.at(-1)===v.key?old:[...old,v.key]);
 const locate=(v:Vertex)=>{setStack([]);setFocus(v.key);go()};
 return <Context.Provider value={{names,terms,graph,open,locate,canComment,comment,request}}>
  {show&&<ProjectMap graph={graph} detail={detail} focus={focus} setFocus={setFocus}/>}
  {children}
  <dialog className="kg-dialog" ref={dialog} onCancel={()=>setStack([])}>
   <div className="kg-bar">{stack.length>1&&<button onClick={()=>setStack(stack.slice(0,-1))}>← Назад</button>}
    <button onClick={()=>setStack([])}>Закрыть</button></div>
   {item&&<ObjectCard item={item}/>}
  </dialog>
 </Context.Provider>;
}

export function ObjectCard({item}:{item:Vertex}){
 const {graph,locate,canComment,comment}=useContext(Context)!;
 const r=item.view.revision;
 const uses=graph.outgoing.get(item.key)??[];
 const used=(graph.incoming.get(item.key)??[]).filter(v=>graph.active.has(v.key));
 const doc=graph.snapshots.get(r.id)?.doc;
 const facts=decode(item.node.kind,item.node.statement);
 const history=useMemo(()=>objectHistory(graph,item),[graph,item]);
 return <Revision.Provider value={r.id}><article className="kg-card">
  <small>{stage(item)} · v{r.version} · {status(item)}</small>
  <h3>{item.node.title}</h3>
  {facts?<dl>{Object.entries(fields(item.node.kind)).map(([key,title])=><div key={key}>
    <dt><strong>{title}</strong></dt><dd>{facts[key]}</dd></div>)}</dl>:<Readable content={item.node.statement}/>}
  <details key={item.key}><summary>История объекта · событий {history.length}</summary>
   {history.map(({item:v,snapshot:s,label,changes})=><section key={s.view.revision.id}>
    <h4>Редакция {s.view.revision.version} · {label}</h4>
    <small>{roles[s.view.revision.author]??s.view.revision.author} · {artifactStates[s.view.status]??s.view.status}</small>
    {v&&v.key!==item.key&&<p><Reference item={v}/></p>}
    {!!changes.length&&<table><thead><tr><th>Поле</th><th>Было</th><th>Стало</th></tr></thead>
    <tbody>{changes.map((c,i)=><tr key={i}><th scope="row">{c.label}</th><td>{c.before??"—"}</td><td>{c.after??"—"}</td></tr>)}</tbody></table>}
   </section>)}
  </details>
  {item.node.file&&<p>Файл · {item.node.file}</p>}
  {item.node.operationId&&<p>Операция · {item.node.operationId}</p>}
  {[uses,used].map((rows,i)=><div key={i}><strong>{i?"Используется в текущих редакциях":"Опирается на"} · {rows.length}</strong>
   {rows.map(v=><div key={v.key}><Reference item={v}/> <small>{stage(v)} · v{v.view.revision.version}</small></div>)}</div>)}
  {graph.broken.get(item.key)?.map(id=><p key={id}>Не удалось однозначно определить источник · {id}</p>)}
  <div className="kg-bar"><button onClick={()=>locate(item)}>Показать на карте</button>{canComment(item)&&<button onClick={()=>comment(item)}>Замечание к пункту</button>}</div>
  {doc&&<details><summary>Открыть документ · {doc.title}</summary><Readable content={doc.summary}/>
   {doc.nodes.map(n=><section key={n.id}><h4>{n.title}</h4><Readable content={n.statement}/></section>)}
   {Object.entries(doc.files).map(([name,value])=><details key={name}><summary>{name}</summary><pre>{value}</pre></details>)}
  </details>}
  <details><summary>Идентификаторы и версия</summary><p>{item.node.id} · {r.id} · {r.author}</p><small>{r.sha256}</small></details>
 </article></Revision.Provider>;
}

export function Reference({item}:{item:Vertex}){
 const reader=useContext(Context);
 const preview=reader?namedText(item.node.statement,reader.names):item.node.statement;
 return <span className="kg-anchor"><button type="button" className="kg-ref" onClick={()=>reader?.open(item)}>{item.node.title}</button>
  <span className="kg-tip" role="tooltip"><strong>{stage(item)} · v{item.view.revision.version} · {status(item)}</strong>
   <span>{preview.slice(0,210)}{preview.length>210?"…":""}</span><small>{item.node.id}</small></span></span>;
}
export function Names({ids}:{ids:string[]}){
 const reader=useContext(Context),rev=useContext(Revision);
 return <>{ids.map((id,i)=>{
  const v=reader?.graph.resolve(id,rev);
  const label=({"DOCUMENT":"Документ целиком","DOCUMENT:title":"Заголовок","DOCUMENT:summary":"Описание","DOCUMENT:apiChange":"Изменение API","DOCUMENT:stepId":"Этап","DOCUMENT:schemaVersion":"Версия схемы"} as Record<string,string>);
  const fallback=Object.hasOwn(label,id)?label[id]:id.startsWith("FILE:")?id.slice(5):id;
  return <span key={i}>{i>0&&" · "}{v?<Reference item={v}/>:<span title={fallback===id?"Нет однозначной ссылки в этой редакции":id}>{fallback}</span>}</span>;
 })}</>;
}
export function Readable({content}:{content:string}){
 const reader=useContext(Context),rev=useContext(Revision);
 if(content.startsWith("UNIT/1 ")){
  try{
   const test=JSON.parse(content.slice(7));
   if(typeof test?.unitTest==="string"&&typeof test.scenario==="string"&&typeof test.source==="string")
    return <details className="artifact-node"><summary>JUnit 5 · {test.unitTest}</summary><p>Сценарий · <Names ids={[test.scenario]}/></p><pre><code>{test.source}</code></pre></details>;
  }catch{ /* Show malformed source as supplied. */ }
 }
 const renderTerms=(text:string)=>text.split(/(?<![\p{L}\p{N}_])([A-ZА-ЯЁ][A-ZА-ЯЁ_0-9]{1,63})(?![\p{L}\p{N}_])/gu).map((token,i)=>{
  if(i%2===0)return token;
  const item=reader?.graph.resolve(token,rev);
  if(item)return <Reference item={item} key={i}/>;
  const term=reader?.terms.get(token);
  if(term?.definitions.size===1&&(!rev||reader&&reader.graph.latest.get(reader.graph.snapshots.get(rev)?.view.revision.type??"")?.view.revision.id===rev))
   return <abbr key={i} title={[...term.definitions][0]}>{token}</abbr>;
  return token;
 });
 const render=(text:string)=>text.split(uuidPattern).map((part,i)=>{
  if(i%2===0)return <span key={i}>{renderTerms(part)}</span>;
  const ref=reader?.names.get(part.toLowerCase());
  if(!ref)return part;
  return <span key={i} className="kg-anchor"><span className="kg-task-name" tabIndex={0} title={part}>{ref.label}</span>
   <span className="kg-tip" role="tooltip"><strong>{ref.label}</strong>
    {ref.description&&<span>{namedText(ref.description,reader!.names).slice(0,280)}</span>}<small>{part}</small></span></span>;
 });
 return <SafeMarkdown content={content} renderText={reader?render:undefined}/>;
}
export function ChangePreview({type,changes}:{type:string;changes:string[]}){
 const reader=useContext(Context);
 const revision=reader?.graph.latest.get(type)?.view.revision.id;
 if(!reader||!revision||!changes.length)return null;
 const rows=affected(reader.graph,revision,changes).filter(r=>r.distance>0);
 return <details className="notice" open><summary>Возможное влияние правок · {rows.length}</summary>
  {rows.map(({item})=><div key={item.key}><Reference item={item}/> · {stage(item)} · {status(item)}</div>)}
  <small>По явным связям сохранённой редакции. Сохранение не перезапускает завершённые этапы.</small>
 </details>;
}
