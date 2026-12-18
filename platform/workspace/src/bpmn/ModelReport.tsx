import {useState} from "react";
import {indexGraph,impact,type Frame} from "./product-network";
import {vertexFacts} from "./formal";
import {save} from "./model";
import type {AuthoringConnection} from "./authoring-api";
import {generateModel,type GeneratedBundle} from "./runtime-api";

export function ModelReport({f,id,connection,choose}:{f:Frame;id:string;connection:AuthoringConnection;choose:(k:string)=>void}){
 const [bundle,show]=useState<GeneratedBundle>(),[error,fail]=useState(""),[busy,wait]=useState(false);
 const [baseline,setBaseline]=useState<number>();
 const {nodes,reverse}=indexGraph(f);
 const facts=f.nodes.filter(n=>!f.stale[n.key]).flatMap(n=>{const data=vertexFacts(n);return data?[{n,data}]:[];});
 const tables=facts.filter(x=>x.n.kind==="DATA"),screens=facts.filter(x=>x.n.kind==="SCREEN");
 const roots=f.nodes.filter(n=>["REQUIREMENT","TABLE","MACHINE","CONSTRAINT"].includes(n.kind)&&!f.stale[n.key]);
 const [limit,more]=useState(30);
 const domains=new Set(tables.map(t=>t.data.entity));
 const complete=(key:string)=>!f.stale[key]&&nodes.has(key);
 const edges=new Map([...reverse].filter(([key])=>complete(key)).map(([k,v])=>[k,v.filter(e=>complete(e.target))]));
 const issues=f.nodes.filter(n=>!!f.stale[n.key]||n.links.some(l=>!complete(l.target)));
 async function generate(){
  wait(true);fail("");show(undefined);
  try{
   const next=await generateModel(connection,id,f.version,f.head,baseline);
   if(next.head!==f.head)throw Error();
   for(const [name,text] of Object.entries(next.files)){
    const bytes=await crypto.subtle.digest("SHA-256",new TextEncoder().encode(text));
    if(next.hashes[name]!==Array.from(new Uint8Array(bytes),b=>b.toString(16).padStart(2,"0")).join(""))throw Error();
   }
   show(next);
  }catch{fail("Проверьте версию графа, обязательные поля и доступность сервера.");}finally{wait(false);}
 }
 return <div className="formal">
  <details><summary>Покрытие и связи · {roots.length} требований и правил · проблем связности {issues.length}</summary>
   <p>Показаны прямые и косвенные зависимости актуальных объектов. Связь с тестом сама по себе не подтверждает его успешное выполнение.</p>
   <div className="formal-scroll"><table className="formal-table"><thead><tr><th>Требование или правило</th><th>Решения</th><th>API</th><th>Код</th><th>Проверки</th></tr></thead>
    <tbody>{roots.slice(0,limit).map(n=>{
     const related=[...impact(edges,[n.key])].slice(1).map(k=>nodes.get(k)!);
     return <tr key={n.key}><td><button onClick={()=>choose(n.key)}>{n.title}</button><small>{n.id}</small></td>
      {[["ADR","DECISION","ARCH_MODEL"],["API","INTERFACE"],["IMPLEMENTATION"],["TEST","SCENARIO","CONTRACT_TEST","AUTOTEST"]].map(types=>{
       const list=related.filter(r=>types.includes(r.kind));
       return <td key={types[0]}>{list.length?list.map(r=><button key={r.key} onClick={()=>choose(r.key)}>{r.title}</button>):"—"}</td>;
      })}</tr>;
    })}</tbody></table></div>
    {roots.length>limit&&<button onClick={()=>more(limit+30)}>Следующие строки</button>}
    {issues.map(n=><p key={n.key}><button onClick={()=>choose(n.key)}>{n.title}</button> · {f.stale[n.key]?"требует пересмотра":"проверьте связи"} {n.links.filter(l=>!complete(l.target)).map(l=>nodes.get(l.target)?.title??l.target).join(", ")}</p>)}
  </details>
  {domains.size>0&&<details><summary>Сущности и поля · {domains.size}</summary>
   <div className="fact-fields">{[...domains].map(entity=><article key={entity}><h4>{entity}</h4>
    <table className="formal-table"><tbody>{tables.filter(t=>t.data.entity===entity).map(({n,data})=>
     <tr key={n.key}><td><button onClick={()=>choose(n.key)}>{data.field}</button></td><td>{data.type} {data.key==="true"?"· PK":data.required==="true"?"· обязательно":""}</td></tr>)}</tbody></table></article>)}</div>
  </details>}
  {facts.some(x=>x.n.kind==="DELIVERY")&&<details><summary>Поставка и среда исполнения</summary>
   {facts.filter(x=>x.n.kind==="DELIVERY").map(({n,data})=><div className="formal-flow" key={n.key}><div>{data.unit}</div><div><button onClick={()=>choose(n.key)}>{data.environment}</button></div><div>{data.check}<small>Откат · {data.rollback}</small></div></div>)}</details>}
  {screens.length>0&&<details><summary>Навигация по экранам</summary>{screens.map(({n,data})=><div className="formal-flow" key={n.key}><div>{data.screen}</div><div><button onClick={()=>choose(n.key)}>{data.event}</button></div><div>{data.next}<small>{data.result}</small></div></div>)}</details>}
  <details><summary>Генерация из модели · OpenAPI, Java DTO, PostgreSQL, тесты</summary>
   <p>Используются согласованные поля «Данные» и операции «Контракт» и числовые границы «Ограничение» текущей версии. Для CRUD нужен первичный ключ. Устаревшие объекты исключены. Для агентов доступны только открытые им данные.</p>
   {f.version>0&&<label>Миграция PostgreSQL к версии {f.version}
    <select value={baseline??""} disabled={busy} onChange={e=>{show(undefined);setBaseline(e.target.value===""?undefined:Number(e.target.value))}}>
     <option value="">Без миграции</option><option value="0">С пустой схемы</option>
     {f.history.filter(h=>h.version>0&&h.version<f.version).map(h=><option key={h.version} value={h.version}>С версии {h.version} · {new Date(h.at).toLocaleString("ru")}</option>)}
    </select></label>}
   {baseline!=null&&<p>Скрипт V…sql добавляет таблицы и необязательные поля. Изменения с риском потери данных блокируют весь скрипт. Перед применением сверьте исходную версию с базой. Файлы отдельных таблиц предназначены для начального создания.</p>}
   <button type="button" disabled={busy} onClick={()=>void generate()}>Сформировать файлы без вызова ИИ</button>
   {error&&<p role="alert">{error}</p>}
   {bundle&&bundle.head===f.head&&<><p>Источников · {bundle.sources.length} · файлов {Object.keys(bundle.files).length}. Публикация и выполнение не запускались.</p>
    {bundle.warnings.map((w,i)=><p key={i}>{w}</p>)}
    {Object.keys(bundle.files).length>0&&<button onClick={()=>save(JSON.stringify(bundle,null,2),"generated-v"+f.version+".json")}>Скачать комплект с SHA-256</button>}
    {Object.entries(bundle.files).map(([file,text])=><details key={file}><summary>{file}</summary><button onClick={()=>save(text,file)}>Скачать {file}</button><pre>{text}</pre></details>)}</>}
  </details>
 </div>;
}
