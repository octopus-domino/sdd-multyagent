import {useState} from "react";
import {missingModelFields,flows,modelIssue,readModel,type Model,type Section,type View} from "./architecture-model";
import "./architecture-model.css";

const views={conceptual:"Концептуальная",system_interfaces:"Системные интерфейсы",application:"Прикладная"};
const kinds={systems:"Система",services:"Сервис",interfaces:"Интерфейс",relationships:"Связь"};
type Props={raw:string;save?:(raw:string)=>void;comment?:(address:string)=>void;busy?:boolean};
type Selection={section:Section;index:number};

export function ArchitectureModel({raw,save,comment,busy}:Props){
 const [view,setView]=useState<View>("conceptual");
 const [selection,select]=useState<Selection>();
 const parsed=readModel(raw);
 const missing=parsed?[]:missingModelFields(raw);
 if(!parsed&&save&&missing.length)return <section className="notice">
  <h4>Заполните пропущенные поля модели</h4>
  {missing.map(({section,index,field,options,alias})=>{
   const row=JSON.parse(raw)[section][index];
   const label=kinds[section]+" "+(row.name||row.id||("№ "+(index+1)))+" · "+field;
   return <form key={section+index+field} onSubmit={e=>{
    e.preventDefault();
    const value=String(new FormData(e.currentTarget).get("value")??"").trim();
    if(!value||options.length&&!options.includes(value))return;
    const updated=JSON.parse(raw);
    const target=updated[section][index];
    if(alias)delete target[alias];
    target[field]=value;
    save(JSON.stringify(updated));
   }}>
    <label>{label}{options.length?<select required name="value" defaultValue={alias?row[alias]:""}>
     <option value="">Выберите систему</option>{options.map(id=><option key={id}>{id}</option>)}</select>
     :<input required name="value"/>}</label>
    <button type="submit" disabled={busy}>{alias?"Заменить systemId на system":"Внести в черновик"}</button>
   </form>;
  })}
 </section>;
 if(!parsed)return <p className="notice error">Модель не удалось прочитать. Проверьте структуру файла в технических данных.</p>;
 const model=parsed;
 const {systems,services}=model;
 const elements=[...systems,...services];
 const edges=flows(model,view);
 const issue=modelIssue(model);
 const selected=selection&&model[selection.section][selection.index];
 const isActive=(section:Section,index:number)=>selection?.section===section&&selection.index===index;
 const choose=(section:Section,index:number)=>select({section,index});
 const element=(id:string)=>{
  const idx=systems.findIndex(x=>x.id===id);
  const section=idx<0?"services":"systems",index=idx<0?services.findIndex(x=>x.id===id):idx;
  const item=model[section][index];
  return item?<button type="button" className="am-node" aria-pressed={isActive(section,index)} onClick={()=>choose(section,index)}>
   <small>{kinds[section]}</small><strong>{item.name||item.id}</strong></button>:<span>{id}</span>;
 };
 const change=(patch:Record<string,string|undefined>)=>{
  if(!selection||!selected)return;
  const row={...selected,...patch};
  const {section,index}=selection;
  save?.(JSON.stringify({...model,[section]:model[section].map((item,i)=>i===index?row:item)}));
 };
 const add=(section:Section)=>{
  const ids=new Set([...elements,...model.interfaces].map(e=>e.id));
  const prefix={systems:"SYS",services:"SERVICE",interfaces:"IF",relationships:"REL"}[section];
  let n=1;
  while(ids.has(prefix+"_"+n))n++;
  const item={id:prefix+"_"+n,name:"Новый элемент"};
  const pair={from:elements[0]?.id,to:elements[1]?.id};
  const row={systems:item,services:{...item,system:systems[0]?.id},interfaces:{...item,...pair},relationships:{...pair,description:"Новая связь"}}[section];
  save?.(JSON.stringify({...model,[section]:[...model[section],row]}));
  setView(section==="interfaces"?"system_interfaces":"application");
  choose(section,model[section].length);
 };
 function inspector(row:Model[Section][number],{section,index}:Selection){
  const address="/"+section+"/"+index+" · "+("id" in row?row.id:row.from+" → "+row.to);
  const endpoints=(key:"system"|"from"|"to",value:string,title:string)=><label>{title}
   <select disabled={busy||!save} value={value} onChange={e=>change({[key]:e.target.value})}>
    {(key==="system"?systems:elements).map(x=><option key={x.id} value={x.id}>{x.name} ({x.id})</option>)}
   </select></label>;
  const linked="id" in row&&(services.some(s=>s.system===row.id)||[...model.relationships,...model.interfaces].some(l=>l.from===row.id||l.to===row.id));
  return <section className="am-detail">
   <div className="actions"><strong>{kinds[section]} · {"id" in row?row.id:index+1}</strong>
    <button type="button" onClick={()=>select(undefined)}>Закрыть</button></div>
   {"name" in row&&<label>Название<input readOnly={!save||busy} value={row.name} maxLength={200} onChange={e=>change({name:e.target.value})}/></label>}
   {"system" in row&&endpoints("system",row.system,"Входит в систему")}
   {"from" in row&&<div className="am-pair">{endpoints("from",row.from,"Источник")}{endpoints("to",row.to,"Получатель")}</div>}
   {"operationId" in row||section==="interfaces"?<label>operationId<input readOnly={!save||busy} value={"operationId" in row?row.operationId??"":""} maxLength={128} onChange={e=>change({operationId:e.target.value||undefined})}/></label>:null}
   {"description" in row&&<label>Описание связи · {[...row.description].length} из 500<textarea readOnly={!save||busy} rows={5} value={row.description} onChange={e=>change({description:e.target.value})}/></label>}
   <div className="actions">{comment&&<button type="button" disabled={busy} onClick={()=>comment(address)}>＋ Замечание к элементу</button>}
    {save&&<button type="button" disabled={busy||linked||((section==="systems"||section==="services")&&model[section].length===1)}
     onClick={()=>{if(window.confirm("Удалить элемент из черновика?")){save(JSON.stringify({...model,[section]:model[section].filter((_,i)=>i!==index)}));select(undefined);}}}>Удалить элемент</button>}
    {save&&linked&&<small>Перед удалением переназначьте связи и сервисы.</small>}</div>
  </section>;
 }
 return <section className="am-board" aria-label="Архитектурная модель">
  <div className="actions">{(Object.keys(views) as View[]).map(k=><button type="button" key={k} aria-pressed={view===k} onClick={()=>{setView(k);select(undefined)}}>{views[k]}</button>)}</div>
  <p className="muted">{view==="conceptual"?"Системы и связи между ними. Внутренние связи показаны в прикладной модели.":view==="system_interfaces"?"Направление вызовов и операции интерфейсов.":"Сервисы сгруппированы по системам. Ниже показаны все связи."} Выберите элемент для {save?"правки":"просмотра"}.</p>
  {issue&&<p role="alert" className="notice error">{issue}</p>}
  {selection&&selected&&inspector(selected,selection)}
  <div className="am-canvas">
   {view!=="system_interfaces"&&<div className="am-systems">{systems.map(s=><div key={s.id}>{element(s.id)}
    {view==="application"&&services.filter(x=>x.system===s.id).map(x=><div key={x.id}>{element(x.id)}</div>)}</div>)}</div>}
   {edges.map(edge=><div key={edge.index} className="am-flow">
    {element(edge.from)}
    <button type="button" className="am-edge" aria-pressed={isActive(edge.section,edge.index)} onClick={()=>choose(edge.section,edge.index)}>
     <small>{view==="system_interfaces"?model.interfaces[edge.index].operationId||model.interfaces[edge.index].id:"Связь "+(edge.index+1)}</small>
     <span>{edge.label}</span>
    </button>{element(edge.to)}
   </div>)}
   {!edges.length&&<p className="muted">В этом представлении нет связей.</p>}
  </div>
  {save&&<div className="actions">{(Object.keys(kinds) as Section[]).map(k=><button type="button" key={k} disabled={busy||model[k].length>={systems:30,services:50,interfaces:50,relationships:100}[k]} onClick={()=>add(k)}>＋ {kinds[k]}</button>)}</div>}
 </section>;
}
