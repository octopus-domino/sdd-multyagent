import {useEffect,useState,type FormEvent} from "react";
import {api,errorText} from "./api";
import {SafeMarkdown} from "./Artifacts";
import {lineDiff} from "./view-model";
import type {Identity} from "./types";

type CatalogRow={documentId:string;activeRevision:string|null;revision:string;title:string;service:string;sha256:string};
type RevisionRow={revision:string;sha256:string;sourceRevision:string;active:boolean;title:string;service:string};
type Doc={documentId:string;revision:string;title:string;source:string;sourceRevision:string;service:string;sha256:string;content:string;active?:boolean;approvalRef?:string};
type Page<T>={rows:T[];hasNext:boolean;offset:number};
const base="/v1/workspace/knowledge";
const docPath=(id:string)=>base+"/documents/"+encodeURIComponent(id);
const revisionPath=(id:string,rev:string)=>docPath(id)+"/revisions/"+encodeURIComponent(rev);
const fresh=()=>({id:"",title:"",service:"calculator",revision:"r-"+crypto.randomUUID(),content:""});
export function KnowledgeWorkspace({token,me}:{token:string;me:Pick<Identity,"permissions">}){
  const write=me.permissions.includes("knowledge:write"),approve=me.permissions.includes("knowledge:activate"),review=write||approve;
  const [catalog,setCatalog]=useState<Page<CatalogRow>|null>(null),[offset,setOffset]=useState(0),[refresh,setRefresh]=useState(0);
  const [selected,setSelected]=useState<CatalogRow|null>(null),[doc,setDoc]=useState<Doc|null>(null),[history,setHistory]=useState<Page<RevisionRow>|null>(null),[historyOffset,setHistoryOffset]=useState(0);
  const [error,setError]=useState(""),[message,setMessage]=useState(""),[busy,setBusy]=useState(false);
  const [draft,setDraft]=useState<ReturnType<typeof fresh>|null>(null),[query,setQuery]=useState(""),[service,setService]=useState("calculator");
  const [hits,setHits]=useState<Doc[]|null>(null),[reference,setReference]=useState(""),[compare,setCompare]=useState<Doc|null>(null);
  useEffect(()=>{
    const controller=new AbortController();
    setCatalog(null);setError("");
    api<Page<CatalogRow>>(token,base+"/documents?offset="+offset,undefined,controller.signal).then(setCatalog).catch(e=>{if(!controller.signal.aborted)setError(errorText(e));});
    return ()=>controller.abort();
  },[token,offset,refresh]);
  useEffect(()=>{
    const controller=new AbortController();setHistory(null);
    if(selected&&review)api<Page<RevisionRow>>(token,docPath(selected.documentId)+"/history?offset="+historyOffset,undefined,controller.signal)
      .then(setHistory).catch(e=>{if(!controller.signal.aborted)setError(errorText(e));});
    return ()=>controller.abort();
  },[token,selected,review,historyOffset,refresh]);
  async function open(row:CatalogRow,revision?:string){
    if(draft&&!window.confirm("Отказаться от несохранённых изменений?"))return;
    setBusy(true);setError("");setMessage("");setCompare(null);setDraft(null);setDoc(null);setSelected(row);setHistoryOffset(0);setReference("");
    try{setDoc(await api<Doc>(token,review?revisionPath(row.documentId,revision??row.activeRevision??row.revision):docPath(row.documentId)));}
    catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  async function search(e:FormEvent){
    e.preventDefault();setBusy(true);setError("");setHits(null);
    try{const result=await api<{results:Doc[]}>(token,base+"/search",{query:query.trim(),service:service.trim(),limit:25});setHits(result.results);}
    catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  async function save(e:FormEvent){
    e.preventDefault();if(!draft||!write)return;setBusy(true);setError("");setMessage("");
    try{
      const data={revision:draft.revision,title:draft.title,service:draft.service,content:draft.content};
      await api(token,docPath(draft.id)+"/revisions",data);
      const next=await api<Doc>(token,revisionPath(draft.id,draft.revision));
      let activeRevision:string|null=null;
      // Preserve the known active revision; a concurrent change is still checked by the server.
      if(selected?.documentId===draft.id)activeRevision=selected.activeRevision;
      setSelected({documentId:draft.id,activeRevision,revision:next.revision,title:next.title,service:next.service,sha256:next.sha256});
      setDoc(next);setDraft(null);setHistoryOffset(0);setRefresh(x=>x+1);setMessage("Новая редакция сохранена. Она не активирована.");
    }catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  async function publish(action:"activate"|"revoke"){
    if(!selected||!doc||!approve||!reference.trim())return;
    if(!window.confirm("Изменить активную редакцию? Это может заблокировать истории со старым закреплённым пакетом знаний. Продолжить?"))return;
    setBusy(true);setError("");setMessage("");
    try{
      await api(token,docPath(selected.documentId)+"/"+action,action==="activate"?
        {revision:doc.revision,expectedCurrentRevision:selected.activeRevision,approvalRef:reference.trim()}:
        {expectedCurrentRevision:selected.activeRevision,reasonRef:reference.trim()});
      const next=await api<Doc>(token,revisionPath(selected.documentId,doc.revision));
      setSelected({...selected,activeRevision:action==="activate"?doc.revision:null});setDoc(next);
      setReference("");setRefresh(x=>x+1);setMessage(action==="activate"?"Редакция активирована.":"Активная редакция отозвана.");
    }catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  async function comparison(revision:string){
    if(!selected||!revision)return;setBusy(true);setError("");
    try{setCompare(await api<Doc>(token,revisionPath(selected.documentId,revision)));}catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  const diff=doc&&compare?lineDiff(compare.content,doc.content):null;
  return <><header className="page-heading"><div><span className="eyebrow">Knowledge Service</span><h1>База знаний</h1><p>Документы, неизменяемые редакции и утверждение человеком.</p></div><div className="actions">
    <button onClick={()=>{setRefresh(x=>x+1);setSelected(null);setDoc(null);setCompare(null);setDraft(null);}}>Обновить</button>
    {write&&<button className="primary" disabled={busy} onClick={()=>{setSelected(null);setDoc(null);setDraft(fresh());setCompare(null);}}>Новый документ</button>}</div></header>
    <p className="notice">Данные из базы знаний. Редактор создаёт черновики, утверждающий активирует или отзывает. Не загружайте секреты и реальные персональные данные. Активация может нарушить закреплённые пакеты текущих задач.</p>
    {error&&<p role="alert" className="notice error">{error}</p>}{message&&<p role="status" className="notice">{message}</p>}
    <section className="panel"><h2>Поиск по активным знаниям</h2><form className="form-grid" onSubmit={search}>
      <label>Запрос<input required maxLength={1000} value={query} onChange={e=>setQuery(e.target.value)}/></label>
      <label>Сервис<input required maxLength={128} value={service} onChange={e=>setService(e.target.value)}/></label>
      <button disabled={busy||!query.trim()||!service.trim()}>Найти</button></form>
      {hits&&<div>{hits.length===0?<p>Нет результатов.</p>:hits.map((h,i)=><details className="source-item" key={h.documentId+":"+i}><summary>{h.title} · {h.revision}</summary><SafeMarkdown content={h.content}/></details>)}</div>}
    </section>
    <section className="panel"><h2>Каталог документов</h2>
      {!catalog?<p>Загрузка каталога…</p>:<><div className="table-scroll"><table><thead><tr><th>Документ</th><th>Сервис</th><th>Активная редакция</th></tr></thead><tbody>
      {catalog.rows.map(row=><tr key={row.documentId}><td><button className="text-button" disabled={busy} onClick={()=>void open(row)}>{row.title}</button><small>{row.documentId}</small></td><td>{row.service}</td><td>{row.activeRevision??"Нет"}</td></tr>)}</tbody></table></div>
      {catalog.rows.length===0&&<p>Документов нет.</p>}<div className="pagination"><button disabled={offset===0||busy} onClick={()=>setOffset(x=>Math.max(0,x-30))}>Назад</button><span>Страница {offset/30+1}</span><button disabled={!catalog.hasNext||busy} onClick={()=>setOffset(x=>x+30)}>Далее</button></div></>}
    </section>
    {draft&&<section className="panel"><h2>Редактор новой версии</h2><form className="form-grid" onSubmit={save}>
      <label>ID документа<input required pattern="[A-Za-z0-9][A-Za-z0-9._-]{0,127}" readOnly={!!selected} value={draft.id} onChange={e=>setDraft({...draft,id:e.target.value})}/></label>
      <label>Название<input required maxLength={300} value={draft.title} onChange={e=>setDraft({...draft,title:e.target.value})}/></label>
      <label>Сервис (ALL — общие знания)<input required pattern="[A-Za-z0-9][A-Za-z0-9._-]{0,127}" value={draft.service} onChange={e=>setDraft({...draft,service:e.target.value})}/></label>
      <label>Редакция<input readOnly value={draft.revision}/></label>
      <label>Импорт Markdown / TXT / JSON<input type="file" accept=".md,.txt,.json,text/plain,application/json" onChange={async e=>{const file=e.target.files?.[0];if(!file)return;if(file.size>180000){setError("Файл слишком большой.");return;}try{const content=await file.text();if(content.length>60000||content.includes("\u0000"))throw Error();setDraft(old=>old?{...old,content}:old);}catch{setError("Не удалось прочитать текстовый файл.");}}}/></label>
      <label>Содержимое<textarea rows={16} required maxLength={60000} value={draft.content} onChange={e=>setDraft({...draft,content:e.target.value})}/></label>
      <div className="actions"><button className="primary" disabled={busy}>Сохранить черновик</button><button type="button" onClick={()=>setDraft(null)}>Отмена</button></div>
    </form></section>}
    {doc&&selected&&!draft&&<section className="panel"><div className="panel-heading"><div><h2>{doc.title}</h2><p>{doc.documentId} · {doc.revision} · {doc.revision===selected.activeRevision?"Активна":"Неактивна"}</p></div>
      {write&&<button disabled={busy} onClick={()=>setDraft({...fresh(),id:doc.documentId,title:doc.title,service:doc.service,content:doc.content})}>Создать новую редакцию</button>}</div>
      <dl><dt>Источник</dt><dd>{doc.source} · {doc.sourceRevision}</dd><dt>SHA-256</dt><dd className="mono wrap">{doc.sha256}</dd></dl><SafeMarkdown content={doc.content}/>
      {approve&&<div className="form-grid"><label>Основание решения<input required maxLength={240} value={reference} onChange={e=>setReference(e.target.value)}/></label><div className="actions"><button disabled={busy||!reference.trim()||doc.revision===selected.activeRevision} onClick={()=>void publish("activate")}>Утвердить и активировать</button><button disabled={busy||!reference.trim()||doc.revision!==selected.activeRevision} onClick={()=>void publish("revoke")}>Отозвать активную редакцию</button></div></div>}
      {review&&history&&<><h3>История редакций</h3>{history.rows.map(row=><div className="approval-rule-row" key={row.revision}><span>{row.revision} {row.active?"· активна":""}</span><button disabled={busy} onClick={()=>void open(selected,row.revision)}>Открыть</button><button disabled={busy||row.revision===doc.revision} onClick={()=>void comparison(row.revision)}>Сравнить</button></div>)}
      <div className="pagination"><button disabled={historyOffset===0||busy} onClick={()=>setHistoryOffset(x=>Math.max(0,x-30))}>Назад</button><button disabled={!history.hasNext||busy} onClick={()=>setHistoryOffset(x=>x+30)}>Далее</button></div></>}
      {compare&&<><h3>Сравнение {compare.revision} → {doc.revision}</h3>{diff?<pre className="diff">{diff.map((line,i)=><span className={"diff-line "+line.kind} key={i}>{line.kind==="add"?"+ ":line.kind==="remove"?"− ":"  "}{line.text||" "}</span>)}</pre>:<div className="split"><pre>{compare.content}</pre><pre>{doc.content}</pre></div>}</>}
    </section>}
  </>;
}
