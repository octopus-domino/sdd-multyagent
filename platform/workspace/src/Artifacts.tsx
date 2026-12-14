import {Children,useState,type ReactNode,type FormEvent} from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import {api,errorText} from "./api";
import {can,lineDiff,previousDraft,roleNames,stepNames} from "./view-model";
import type {Details,Draft,Identity} from "./types";
import {TypedArtifact} from "./TypedArtifact";
import {ValidationReport} from "./ValidationReport";
import {RequirementsEditor,canEditRequirements} from "./RequirementsEditor";

/** Модельный Markdown рассматривается как данные: нет raw HTML, внешних ссылок и загрузки изображений. */
export function SafeMarkdown({content,renderText}:{content:string;renderText?:(s:string)=>ReactNode}){
  const inline=(children:ReactNode)=>Children.map(children,c=>typeof c==="string"?renderText?.(c)??c:c);
  return <div className="markdown"><ReactMarkdown skipHtml remarkPlugins={[remarkGfm]} urlTransform={()=>""} components={{
    ...(renderText?{
      p:({children})=><p>{inline(children)}</p>,li:({children})=><li>{inline(children)}</li>,
      td:({children})=><td>{inline(children)}</td>,strong:({children})=><strong>{inline(children)}</strong>,
      em:({children})=><em>{inline(children)}</em>,
      code:({children,className})=><code className={className}>{typeof children==="string"&&/^(?:[A-Z][A-Z_0-9]{2,63}|[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12})$/.test(children)?inline(children):children}</code>
    }:{}),
    a:({children})=><span>{inline(children)}</span>,
    img:({alt})=><span>[Изображение: {alt||"не отображается"}]</span>
  }}>{content}</ReactMarkdown></div>;
}
function download(draft:Draft){
  const blob=new Blob([draft.content],{type:"text/plain;charset=utf-8"});
  const url=URL.createObjectURL(blob);
  const a=document.createElement("a");
  a.href=url;a.download=draft.stepId.replace(/[^a-z0-9-]/gi,"_")+"-v"+draft.attempt+(draft.validation?.status==="PASS"?".json":draft.validation?".txt":".md");
  a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
}
function NoteForm({token,details,draft,onChanged}:{token:string;details:Details;draft:Draft;onChanged:()=>void}){
  const [body,setBody]=useState(""),[line,setLine]=useState(""),[busy,setBusy]=useState(false),[error,setError]=useState("");
  async function submit(e:FormEvent){
    e.preventDefault();setBusy(true);setError("");
    try {
      await api(token,"/v1/workspace/runs/"+details.summary.id+"/notes",{
        expectedVersion:details.summary.version,stepId:draft.stepId,attempt:draft.attempt,sha256:draft.sha256,
        body:body.trim(),...(line?{line:Number(line)}:{})});
      setBody("");setLine("");onChanged();
    }catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  return <form className="note-form" onSubmit={submit}>
    <h3>Добавить замечание</h3>
    <p className="tiny muted">Замечание привязано к этой редакции. Оно не является формальным согласованием и не запускает доработку автоматически.</p>
    <label>Строка (необязательно)<input type="number" min={1} max={draft.content.split(/\r?\n/).length} value={line} onChange={e=>setLine(e.target.value)}/></label>
    <label>Замечание<textarea required rows={3} maxLength={1500} value={body} onChange={e=>setBody(e.target.value)}/></label>
    {error&&<p role="alert" className="notice error">{error}</p>}
    <button className="primary" disabled={busy||!body.trim()}>{busy?"Сохранение…":"Сохранить замечание"}</button>
  </form>;
}
/** Явное решение о доработке, привязанное к точной редакции и версии run. */
function ReworkForm({token,details,draft,notes,onChanged}:{token:string;details:Details;draft:Draft;notes:Details["notes"];onChanged:()=>void}){
  const [feedback,setFeedback]=useState(""),[busy,setBusy]=useState(false),[error,setError]=useState("");
  async function submit(e:FormEvent){
    e.preventDefault();
    if(!feedback.trim()||!window.confirm("Вернуть этот артефакт на доработку? Зависимые результаты пересчитываются; независимые редакции проходят повторную проверку."))return;
    setBusy(true);setError("");
    try{
      await api(token,"/v1/runs/"+details.summary.id+"/rework-artifact",{
        expectedVersion:details.summary.version,snapshotSha256:details.summary.snapshotSha256,
        stepId:draft.stepId,attempt:draft.attempt,sha256:draft.sha256,feedback:feedback.trim()});
      setFeedback("");onChanged();
    }catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  return <form className="note-form" onSubmit={submit}><h3>Отправить специалисту на доработку</h3>
    <p className="muted">Сохраняются проверенные предыдущие материалы. Выбранный и зависимые артефакты пересчитываются; независимые последующие редакции могут использоваться повторно только после новой проверки. Решения по изменившимся материалам проверяются заново.</p>
    {notes.length>0&&<button type="button" onClick={()=>setFeedback(notes.map(n=>n.author+": "+n.body).join("\n").slice(0,1500))}>Вставить сохранённые замечания</button>}
    <label>Задание на доработку<textarea required rows={5} maxLength={1500} value={feedback} onChange={e=>setFeedback(e.target.value)}/></label>
    {error&&<p role="alert" className="notice error">{error}</p>}
    <button className="primary" disabled={busy||!feedback.trim()}>{busy?"Отправка…":"Отправить на доработку"}</button>
  </form>;
}
/** Реестр результатов и история редакций; просмотр не изменяет состояние процесса. */
export function Artifacts({token,me,details,onChanged}:{token:string;me:Identity;details:Details;onChanged:()=>void}){
  const [step,setStep]=useState(""),[revision,setRevision]=useState("current"),[mode,setMode]=useState("read");
  const groups=Array.from(new Set(details.history.map(d=>d.stepId)));
  const selectedStep=groups.includes(step)?step:groups[0];
  const versions=details.history.filter(d=>d.stepId===selectedStep).sort((a,b)=>b.attempt-a.attempt);
  const current=details.drafts.find(d=>d.stepId===selectedStep);
  const chosen=(revision==="current"?(current??versions[0]):versions.find(d=>String(d.attempt)===revision))??versions[0];
  if(!chosen)return <section className="panel empty"><h3>Результатов пока нет</h3><p>Здесь появятся материалы после выполнения заданий.</p></section>;
  const isCurrent=!!current&&current.attempt===chosen.attempt&&current.sha256===chosen.sha256;
  const s=details.summary;
  const stepIndex=me.steps.findIndex(x=>x.id===chosen.stepId);
  const failedCurrent=s.status==="BLOCKED"&&stepIndex===s.step&&chosen.attempt===versions[0].attempt&&!isCurrent;
  const canRework=details.workflowCurrent!==false&&me.id!==details.creator&&chosen.stage===s.stage&&stepIndex>=0&&stepIndex<=s.step
    &&(isCurrent||failedCurrent)&&(s.status==="BLOCKED"?can(me,"operate"):s.status==="WAITING_HUMAN"&&can(me,"gate:"+s.stage));
  const previous=previousDraft(details.history,chosen);
  const diff=previous?lineDiff(previous.content,chosen.content):null;
  const notes=details.notes.filter(n=>n.stepId===chosen.stepId&&n.attempt===chosen.attempt&&n.sha256===chosen.sha256);
  return <div className="artifact-layout">
    <aside className="panel artifact-list"><h3>Результаты <span className="muted">{groups.length}</span></h3>
      {groups.map(id=>{const d=details.drafts.find(x=>x.stepId===id);return <button key={id} className={"artifact-link "+(id===selectedStep?"selected":"")} onClick={()=>{setStep(id);setRevision("current");setMode("read");}}>
        <span className="file-mark">▤</span><span><strong>{stepNames[id]??id}</strong><small>{d?roleNames[d.role]+" · попытка "+d.attempt+(d.reusedFromAttempt?" · повторная проверка":""):details.summary.reuseSteps?.includes(id)?"Ожидает повторной проверки":"Только предыдущие редакции"}</small></span></button>;})}
    </aside>
    <section className="panel artifact-document">
      <div className="panel-heading"><div><span className="eyebrow">{roleNames[chosen.role]} · {isCurrent?"Текущая редакция":"Предыдущая редакция"}{chosen.reusedFromAttempt?" · повторно проверена редакция "+chosen.reusedFromAttempt:""}</span><h2>{details.summary.graphVersion===1&&chosen.stepId==="architecture"?"Архитектура и API (история)":stepNames[chosen.stepId]??chosen.stepId}</h2></div><button onClick={()=>download(chosen)}>Скачать оригинал</button></div>
      <div className="toolbar">
        <label>Редакция<select value={revision==="current"?"current":String(chosen.attempt)} onChange={e=>setRevision(e.target.value)}><option value="current">{current?"Текущая":"Последняя из истории"}</option>{versions.map(d=><option key={d.attempt} value={d.attempt}>Попытка {d.attempt}</option>)}</select></label>
        <div className="segmented" aria-label="Режим просмотра">{[["read","Документ"],["raw","Исходник"],["diff","Сравнение"],["validation","Проверки"]].map(([key,title])=><button key={key} className={mode===key?"selected":""} onClick={()=>setMode(key)} aria-pressed={mode===key}>{title}</button>)}</div>
      </div>
      <div className="notice">{chosen.editedBy?"Редакция человека: "+chosen.editedBy+". ":"Проект агента. "}{chosen.validation?.status==="PASS"?"Формальная проверка пройдена.":chosen.validation?"Проверка заблокирована; результат не передан следующей роли.":"Проверка формата не зарегистрирована."} Сборка и тестирование подтверждаются отдельно.</div>
      {isCurrent&&canEditRequirements(me,details,chosen)&&<RequirementsEditor key={chosen.sha256+":"+s.version} token={token} details={details} draft={chosen} onChanged={onChanged}/>}
      {mode==="validation"?<ValidationReport report={chosen.validation}/>:mode==="read"?(chosen.validation?<TypedArtifact draft={chosen}/>:<SafeMarkdown content={chosen.content}/>):mode==="raw"?<pre className="code-lines">{chosen.content.split(/\r?\n/).map((line,i)=><span className="code-line" key={i}><span className="line-no">{i+1}</span><span>{line||" "}</span></span>)}</pre>:
        !previous?<div className="empty">Предыдущей редакции ещё нет.</div>:<><p className="muted">Сравнение попыток {previous.attempt} → {chosen.attempt}</p>{diff?<pre className="diff">{diff.map((line,i)=><span className={"diff-line "+line.kind} key={i}>{line.kind==="add"?"+ ":line.kind==="remove"?"− ":"  "}{line.text||" "}</span>)}</pre>:<div className="split"><pre>{previous.content}</pre><pre>{chosen.content}</pre></div>}</>}
      <details className="provenance"><summary>Происхождение и контрольные суммы</summary><dl><dt>Попытка</dt><dd>{chosen.attempt}</dd><dt>Хеш результата</dt><dd className="mono wrap">{chosen.sha256}</dd>{chosen.editedBy&&<><dt>Редактор</dt><dd>{chosen.editedBy}</dd><dt>Исходная редакция</dt><dd>{chosen.editedFromAttempt}</dd></>}<dt>Исходная модель</dt><dd>{chosen.modelRevision}</dd><dt>Хеш модели</dt><dd className="mono wrap">{chosen.modelSha256}</dd><dt>Паспорт роли</dt><dd className="mono wrap">{chosen.contractSha256}</dd></dl></details>
      <section className="notes"><h3>Замечания к этой редакции ({notes.length})</h3>{notes.length===0&&<p className="muted">Замечаний нет.</p>}
        {notes.map(note=><article className="note" key={note.id}><div className="note-header"><strong>{note.author}</strong><time>{new Date(note.createdAt).toLocaleString("ru-RU")}</time></div>{note.line!==null&&<span className="tag">Строка {note.line}</span>}<p className="plain">{note.body}</p></article>)}
        {isCurrent&&can(me,"note")&&<NoteForm key={chosen.sha256+chosen.attempt} token={token} details={details} draft={chosen} onChanged={onChanged}/>}
        {canRework&&<ReworkForm key={chosen.sha256+chosen.attempt+":"+s.version} token={token} details={details} draft={chosen} notes={notes} onChanged={onChanged}/>}
      </section>
    </section>
  </div>;
}
