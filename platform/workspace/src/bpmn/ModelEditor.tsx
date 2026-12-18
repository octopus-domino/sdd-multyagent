import {fields,decode} from "./formal";
import {FactInputs} from "./FormalView";
import {useState} from "react";
import {relations,type Frame,type Vertex,type Patch,type Edge} from "./product-network";
import {combinations,encode,kinds,spec,checkSpec,type Spec} from "./model";

function Grid({initial,machine}:{initial?:Spec;machine:boolean}){
 const [cols,columns]=useState(initial?.fields??(machine?["Состояние","Событие"]:[""]));
 const [values,set]=useState(initial?.domains.map(d=>d.map(v=>v.replaceAll("%","%25").replaceAll(",","%2C")).join(", "))??cols.map(()=>""));
 const [start,first]=useState(initial?.initial??"");
 const [data,update]=useState<Record<string,string[]>>(()=> {
  const result:Record<string,string[]>={};
  for(const [i,rows] of [initial?.rows,initial?.examples].entries())
   for(const row of rows??[])(result[JSON.stringify(row.slice(0,-1))]??=["",""])[i]=row.at(-1)!;
  return result;
 });
 const domains=values.map(v=>v.split(",").map(x=>x.trim().replaceAll("%2C",",").replaceAll("%25","%")).filter(Boolean));
 let keys:string[][]=[],error="";
 try{keys=combinations(domains);}catch(e){error=(e as Error).message;}
 const rows:string[][]=[],examples:string[][]=[];
 for(const key of keys){
  const [out,expected]=data[JSON.stringify(key)]??["",""];
  rows.push([...key,out.trim()]);
  if(expected.trim())examples.push([...key,expected.trim()]);
 }
 return <fieldset><legend>{machine?"Переходы":"Условия"}</legend>
  {cols.map((c,i)=><div className="pn-diff" key={i}>
    <label>Поле {i+1}<input required maxLength={128} readOnly={machine} value={c} onChange={e=>columns(cols.map((x,j)=>i===j?e.target.value:x))}/></label>
    <label>Значения через запятую<input title="Внутри значения обозначайте запятую как %2C" required maxLength={4096} placeholder={machine?i?"ввод, сброс":"ввод, ошибка":"да, нет"} value={values[i]} onChange={e=>set(values.map((x,j)=>i===j?e.target.value:x))}/></label>
  </div>)}
  {!machine&&<div className="pn-tools"><button type="button" disabled={cols.length>=8} onClick={()=>{columns([...cols,""]);set([...values,""]);}}>Добавить поле</button>
    <button type="button" disabled={cols.length===1} onClick={()=>{columns(cols.slice(0,-1));set(values.slice(0,-1));}}>Убрать поле</button></div>}
  {machine&&<label>Начальное состояние<select required value={start} onChange={e=>first(e.target.value)}><option value="">Выберите</option>{domains[0].map((x,i)=><option key={i}>{x}</option>)}</select></label>}
  {error?<small>{error}</small>:<>
   <p>Заполните все результаты и хотя бы один независимый контрольный пример.</p>
   <div className="model-scroll"><table><thead><tr>{[...cols,"Результат","Ожидается"].map((x,i)=><th key={i}>{x}</th>)}</tr></thead>
    <tbody>{keys.map((key,i)=>{
     const id=JSON.stringify(key),pair=data[id]??["",""];
     return <tr key={id}>{key.map((v,j)=><td key={j}>{v}</td>)}{pair.map((v,j)=>{
      const props={"aria-label":(j?"Ожидается ":"Результат ")+key.join(" "),required:!j,value:v,
       onChange:(e:{target:{value:string}})=>update({...data,[id]:pair.map((x,k)=>k===j?e.target.value:x)})};
      return <td key={j}>{machine?<select {...props}><option value="">—</option>{domains[0].map(x=><option key={x}>{x}</option>)}</select>:<input maxLength={128} {...props}/>}</td>;
     })}</tr>;
    })}</tbody></table></div></>}
  <input type="hidden" name="body" value={keys.length&&examples.length?encode({fields:cols.map(c=>c.trim()),domains,initial:machine?start:undefined,rows,examples}):""}/>
 </fieldset>;
}

export function ModelEditor({f,n,submit,cancel}:{f:Frame;n?:Vertex;submit:(p:Patch)=>void;cancel:()=>void}){
 const [kind,pick]=useState(n?.kind??"REQUIREMENT"),[error,fail]=useState(""),[links,connect]=useState<Edge[]>(n?.links??[]);
 const [term,search]=useState(""),[relation,select]=useState("depends");
 const initial=n&&decode(kind,n.body);
 const typed=Object.keys(fields(kind)).length>0;
 const index=new Map(f.nodes.map(v=>[v.key,v]));
 const patch={project:f.project,base:f.head,ref:"product-model",paths:[]};
 return <div className="pn-editor"><form onSubmit={e=>{
  e.preventDefault();
  const data=new FormData(e.currentTarget);
  const get=(k:string)=>String(data.get(k)??"").trim();
  const id=get("id"),body=typed?"MODEL/1 "+JSON.stringify(Object.fromEntries(Object.keys(fields(kind)).map(k=>[k,get("fact-"+k)]))):get("body");
  if(typed&&Object.keys(fields(kind)).some(k=>!get("fact-"+k)))return fail("Заполните все поля.");
  if(typed&&Object.keys(fields(kind)).reduce((sum,k)=>sum+get("fact-"+k).length,0)>1000)return fail("Сократите значения полей до 1000 знаков суммарно.");
  if(kind==="DATA"&&get("fact-key")==="true"&&get("fact-required")!=="true")return fail("Ключ должен быть обязательным.");
  if(kind==="API"&&(["GET","DELETE"].includes(get("fact-method"))&&get("fact-request")!=="-"||get("fact-status")==="204"&&get("fact-response")!=="-"))return fail("Для пустого тела запроса или ответа укажите дефис.");
  if(!n&&index.has("note:"+id))return fail("Этот ID уже занят.");
  if(!body)return fail("Заполните поля, результаты и хотя бы один контрольный пример.");
  if(body.length>32000)return fail("Размер элемента превышает 32 000 символов.");
  if(kind==="TABLE"||kind==="MACHINE"){
   const rule=spec({kind,body});
   if(!rule)return fail("Проверьте значения полей.");
   const issue=checkSpec(rule);
   if(issue)return fail(issue);
  }
  if(kind==="TEST"&&!links.some(e=>e.type==="verifies"))return fail("Укажите связь «проверяет».");
  submit({...patch,notes:[{id,kind,expected:n?.sha,baseVersion:f.version,title:get("title"),body,file:get("file"),share:data.has("share"),links}]});
 }}>
  <div className="pn-diff"><label>Тип<select value={kind} disabled={!!n} onChange={e=>pick(e.target.value)}>{Object.entries(kinds).map(([v,t])=><option key={v} value={v}>{t}</option>)}</select></label>
   <label>ID<input name="id" required maxLength={80} pattern="[A-Za-z0-9][A-Za-z0-9._\-]*" defaultValue={n?.id} readOnly={!!n}/></label></div>
  <label>Название<input name="title" required maxLength={200} defaultValue={n?.title}/></label>
  {kind==="PROCESS"?<ProcessTable initial={n?.body}/>:kind==="TABLE"||kind==="MACHINE"?<Grid key={kind} initial={n&&spec(n)} machine={kind==="MACHINE"}/>:typed?<>{n&&!initial&&<details open><summary>Прежний текст для сопоставления</summary><p>{n.body}</p></details>}<FactInputs kind={kind} initial={initial} key={kind}/></>:<label>Содержание<textarea name="body" required rows={4} maxLength={32000} defaultValue={n?.body}/></label>}
  {kind==="CONSTRAINT"&&<p>Задайте условие допустимого значения. Для числовой границы используйте точку. Код ошибки применяется при нарушении условия.</p>}
  {kind==="API"&&<p>Укажите путь без параметров, уникальное имя операции, имена сущностей и код 2xx. Дефис означает отсутствие тела.</p>}
  {kind==="DATA"&&<p>Имя поля и сущности задайте латиницей. Для каждой сущности укажите один обязательный ключ, если нужен CRUD.</p>}
  <label>Связанный путь в Git<input name="file" maxLength={500} defaultValue={n?.file}/></label>
  <fieldset><legend>Связи</legend>
   {links.map((e,i)=><p key={i}>{relations[e.type]} → {index.get(e.target)?.title??e.target} <button type="button" onClick={()=>connect(links.filter((_,k)=>k!==i))}>Убрать</button></p>)}
   <select aria-label="Тип связи" value={relation} onChange={e=>select(e.target.value)}>{Object.entries(relations).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select>
   <input aria-label="Поиск связи" placeholder="Поиск по названию или ID" value={term} onChange={e=>search(e.target.value)}/>
   {term&&f.nodes.filter(x=>x.key!==n?.key&&!f.stale[x.key]&&(x.id+" "+x.title).toLowerCase().includes(term.toLowerCase())).slice(0,12).map(x=>
    <button type="button" key={x.key} disabled={links.some(l=>l.type===relation&&l.target===x.key)} onClick={()=>{connect([...links,{type:relation,target:x.key}]);search("");}}>{x.id} · {x.title} · {x.source}</button>)}
  </fieldset>
  <label><input type="checkbox" name="share" defaultChecked={n?.share}/> Открыть агентам после согласования и подключения версии модели</label>
  {error&&<p role="alert">{error}</p>}
  <div className="pn-tools"><button>Посмотреть изменения</button><button type="button" onClick={cancel}>Отмена</button>
   {n&&<button type="button" onClick={()=>submit({...patch,notes:[{id:n.id,delete:true} as Patch["notes"][number]]})}>Предложить удаление</button>}</div>
 </form></div>;
}

type Step={id:string;name:string;type:string};
type Transition={id:string;name:string;source:string;target:string};
const stepLabels:Record<string,string>={
 startEvent:"Начало",endEvent:"Конец",task:"Задача",userTask:"Задача пользователя",manualTask:"Ручная операция",
 serviceTask:"Сервис",businessRuleTask:"Бизнес-правило",sendTask:"Отправка",receiveTask:"Получение",
 exclusiveGateway:"Выбор одного пути",inclusiveGateway:"Выбор нескольких путей",parallelGateway:"Параллельные пути",
 intermediateCatchEvent:"Ожидание события",intermediateThrowEvent:"Генерация события",eventBasedGateway:"Выбор по событию",callActivity:"Вызов процесса"
};
function ProcessTable({initial}:{initial?:string}){
 const [{nodes,flows},set]=useState<{nodes:Step[];flows:Transition[]}>(()=>initial?JSON.parse(initial):{
  nodes:[{id:"Start",type:"startEvent",name:"Начало"},{id:"End",type:"endEvent",name:"Конец"}],
  flows:[{id:"Flow",source:"Start",target:"End",name:""}]
 });
 const full=nodes.length+flows.length>=500;
 const update=(s:Step,patch:Partial<Step>)=>set({nodes:nodes.map(n=>n===s?{...n,...patch}:n),flows});
 const route=(t:Transition,patch:Partial<Transition>)=>set({nodes,flows:flows.map(e=>e===t?{...e,...patch}:e)});
 const choices=(end:"source"|"target")=>nodes.filter(n=>n.type!==(end==="source"?"endEvent":"startEvent"));
 return <section className="model-scroll">
  <input type="hidden" name="body" value={nodes.length?JSON.stringify({nodes,flows}):""}/>
  <h4>Шаги бизнес-процесса</h4>
  <table><thead><tr><th>Название</th><th>Тип</th><th>Действие</th></tr></thead>
  <tbody>{nodes.map(s=>{
   const outgoing=flows.some(e=>e.source===s.id),incoming=flows.some(e=>e.target===s.id);
   return <tr key={s.id}>
    <td><input aria-label="Название шага" maxLength={480} placeholder={s.id} value={s.name} onChange={e=>update(s,{name:e.target.value})}/></td>
    <td><select aria-label="Тип шага" value={s.type} onChange={e=>update(s,{type:e.target.value})}>
     {Object.entries(stepLabels).map(([v,label])=><option key={v} value={v} disabled={v==="endEvent"&&outgoing||v==="startEvent"&&incoming}>{label}</option>)}
    </select></td>
    <td><button type="button" disabled={nodes.length===1||incoming||outgoing} title="Сначала перенаправьте или удалите связанные переходы" onClick={()=>set({nodes:nodes.filter(n=>n!==s),flows})}>Убрать</button></td>
   </tr>;
  })}</tbody></table>
  <button type="button" disabled={full} onClick={()=>set({nodes:[...nodes,{id:"Step_"+crypto.randomUUID(),type:"task",name:""}],flows})}>Добавить шаг</button>
  <h4>Переходы</h4>
  <table><thead><tr><th>Откуда</th><th>Куда</th><th>Название</th><th>Действие</th></tr></thead>
   <tbody>{flows.map(t=><tr key={t.id}>
    {(["source","target"] as const).map(end=><td key={end}><select aria-label={end==="source"?"Откуда":"Куда"} value={t[end]} onChange={e=>route(t,{[end]:e.target.value})}>
     {choices(end).map(s=><option key={s.id} value={s.id}>{s.name||s.id}</option>)}
    </select></td>)}
    <td><input aria-label="Название перехода" maxLength={480} value={t.name} onChange={e=>route(t,{name:e.target.value})}/></td>
    <td><button type="button" onClick={()=>set({nodes,flows:flows.filter(e=>e!==t)})}>Убрать</button></td>
   </tr>)}</tbody></table>
  <button type="button" disabled={full||!choices("source").length||!choices("target").length} onClick={()=>set({nodes,flows:[...flows,{
   id:"Flow_"+crypto.randomUUID(),source:choices("source")[0].id,target:choices("target")[0].id,name:""
  }]})}>Добавить переход</button>
 </section>;
}
