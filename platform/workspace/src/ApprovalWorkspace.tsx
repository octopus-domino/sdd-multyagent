import {useEffect,useState,type FormEvent} from "react";
import {api,errorText} from "./api";
import {usePoll} from "./usePoll";
import {SafeMarkdown} from "./Artifacts";
import {TypedArtifact} from "./TypedArtifact";
import {RequirementsEditor,canEditRequirements} from "./RequirementsEditor";
import {artifactNames,approvalStatus,name,previewRoute} from "./approval-model";
import type {ApprovalConfig,ApprovalRule,ConfigView,PolicyDefinition,PublishedPolicy,Route,RunApprovalView,Round,Slot,InboxView,Event} from "./approval-types";
import type {Details,Identity} from "./types";

function download(name:string,text:string){
 const url=URL.createObjectURL(new Blob([text],{type:"application/xml;charset=utf-8"}));
 const a=document.createElement("a");a.href=url;a.download=name;a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
}
function Stamp({status}:{status:string}) {
 return <span className={"status "+(["APPROVED","APPROVE"].includes(status)?"complete":["REJECT","REWORK","SUPERSEDED","CANCELLED"].includes(status)?"blocked":"waiting_human")}>{approvalStatus[status]??status}</span>;
}
/** Графическая схема именно выбранной конфигурации, не редактор произвольных исполняемых XML. */
function RouteDiagram({route,assignments,round}:{route:Route;assignments:Record<string,string>;round?:Round}){
 const roleBox=(role:string)=>{const slot=round?.slots.find(s=>s.role===role);return <div className="approval-node" key={role}><strong>{name(role)}</strong><small>{slot?.assignee??assignments[role]??"Не назначен"}</small>{slot&&<Stamp status={slot.status}/>}</div>;};
 return <div className="approval-diagram" aria-label="Маршрут согласования">
   <div className="approval-node approval-start">Проверенный артефакт</div><div className="approval-arrow">↓</div>
   <div className="approval-node approval-start">DMN · {artifactNames[route.type]??route.type}</div><div className="approval-arrow">↓</div>
   <div className="approval-fork">{route.mode==="PARALLEL"?"Параллельное ревью: все обязательные":"Последовательное ревью в заданном порядке"}</div>
   <div className={"approval-reviewers "+(route.mode==="SEQUENTIAL"?"sequential":"")}>{route.reviewers.map(roleBox)}</div>
   <div className="approval-arrow">↓</div><div className="approval-node approval-start">Все согласующие подтвердили редакцию</div>
   <div className="approval-arrow">↓</div><div className="approval-owner">{roleBox(route.owner)}</div>
   {route.externalEvidence&&<p className="notice">Владелец регистрирует подтверждение внешнего согласования.</p>}
   <div className="approval-arrow">↓</div><div className="approval-node approval-start">Утверждение этой редакции</div>
   <p className="tiny muted">Отрицательное решение на любом шаге отменяет оставшиеся задачи. Срок каждого задания: {route.dueHours} ч; напоминание за {route.reminderMinutes} мин; эскалация через {route.escalationHours} ч просрочки к {name(route.escalationRole)}.</p>
 </div>;
}
function RuleEditor({type,rule,min,roles,disabled,onChange}:{type:string;rule:ApprovalRule;min:ApprovalRule;roles:string[];disabled:boolean;onChange:(rule:ApprovalRule)=>void}){
 const set=(patch:Partial<ApprovalRule>)=>onChange({...rule,...patch});
 const reorder=(i:number,delta:number)=>{const next=[...rule.reviewers];const j=i+delta;if(j<0||j>=next.length)return;[next[i],next[j]]=[next[j],next[i]];set({reviewers:next});};
 return <fieldset disabled={disabled} className="approval-settings"><legend>{artifactNames[type]??type}</legend>
  <div className="notice">Утверждающий: <strong>{name(rule.owner)}</strong>. Обязательный минимум: {min.reviewers.map(name).join(", ")}. Минимум нельзя удалить из интерфейса.</div>
  <label>Порядок ревью<select value={rule.mode} onChange={e=>set({mode:e.target.value as ApprovalRule["mode"]})}><option value="PARALLEL">Параллельно</option><option value="SEQUENTIAL">Последовательно</option></select></label>
  <h3>Согласующие и порядок</h3>
  {rule.reviewers.map((role,i)=><div className="approval-rule-row" key={role}><span>{i+1}. {name(role)} {min.reviewers.includes(role)&&<small>Обязательно</small>}</span><button type="button" disabled={i===0} onClick={()=>reorder(i,-1)}>↑</button><button type="button" disabled={i===rule.reviewers.length-1} onClick={()=>reorder(i,1)}>↓</button><button type="button" disabled={min.reviewers.includes(role)} onClick={()=>set({reviewers:rule.reviewers.filter(r=>r!==role)})}>Убрать</button></div>)}
  <label>Добавить согласующего<select value="" onChange={e=>e.target.value&&set({reviewers:[...rule.reviewers,e.target.value]})}><option value="">Выбрать роль</option>{roles.filter(r=>r!==rule.owner&&!rule.reviewers.includes(r)).map(r=><option key={r} value={r}>{name(r)}</option>)}</select></label>
  <label className="check"><input type="checkbox" checked={rule.architectureReviewer} disabled={min.architectureReviewer||rule.owner==="architect"} onChange={e=>set({architectureReviewer:e.target.checked})}/> Архитектор при архитектурном влиянии</label>
  <label className="check"><input type="checkbox" checked={rule.externalReviewer} onChange={e=>set({externalReviewer:e.target.checked})}/> ИБ при необходимости внешнего согласования</label>
  <label className="check"><input type="checkbox" checked={rule.securityReviewer} disabled={min.securityReviewer} onChange={e=>set({securityReviewer:e.target.checked})}/> ИБ при влиянии на безопасность</label>
  <div className="split"><label>Срок задания, часы<input type="number" min={1} max={720} value={rule.dueHours} onChange={e=>set({dueHours:Number(e.target.value)})}/></label><label>Напомнить за, минуты<input type="number" min={0} max={rule.dueHours*60} value={rule.reminderMinutes} onChange={e=>set({reminderMinutes:Number(e.target.value)})}/></label>
  <label>Эскалация после срока, часы<input type="number" min={0} max={720} value={rule.escalationHours} onChange={e=>set({escalationHours:Number(e.target.value)})}/></label><label>Получатель эскалации<select value={rule.escalationRole} onChange={e=>set({escalationRole:e.target.value})}>{roles.map(r=><option key={r} value={r}>{name(r)}</option>)}</select></label></div>
  <label className="check"><input type="checkbox" checked={rule.delegation} onChange={e=>set({delegation:e.target.checked})}/> Разрешить делегирование в пределах полномочий роли</label>
 </fieldset>;
}
/** Версионируемая матрица, редактор назначений, граф и экспорт. */
export function ApprovalSettings({token,me}:{token:string;me:Identity}){
 const admin=me.permissions.includes("approval:admin");
 const [data,setData]=useState<ConfigView|null>(null),[draft,setDraft]=useState<ApprovalConfig|null>(null),[version,setVersion]=useState<PolicyDefinition|null>(null);
 const [type,setType]=useState("REQUIREMENTS"),[arch,setArch]=useState(true),[external,setExternal]=useState(false),[security,setSecurity]=useState(true),[busy,setBusy]=useState(false),[error,setError]=useState(""),[page,setPage]=useState(0),[xml,setXml]=useState<"dmn"|"parallelBpmn"|"sequentialBpmn">("dmn");
 useEffect(()=>{const abort=new AbortController();setError("");api<ConfigView>(token,"/v1/approvals/config?offset="+page,undefined,abort.signal).then(result=>{
  if(abort.signal.aborted)return;setData(result);setDraft(old=>old??structuredClone(result.active?.config??{rules:result.defaults,assignees:{}}));
 }).catch(e=>{if(!abort.signal.aborted)setError(errorText(e));});return()=>abort.abort();},[token,page]);
 async function readVersion(id:string){setBusy(true);setError("");try{setVersion(await api<PolicyDefinition>(token,"/v1/approvals/policies/"+id));}catch(e){setError(errorText(e));}finally{setBusy(false);}}
 async function publish(e:FormEvent){e.preventDefault();if(!draft||!data||!admin)return;
  if(!window.confirm("Опубликовать новую неизменяемую редакцию? Она будет применяться к новым историям."))return;
  setBusy(true);setError("");try{
    const published=await api<PublishedPolicy>(token,"/v1/approvals/policies",{expectedActive:data.active?.id??null,config:draft});
    const result=await api<ConfigView>(token,"/v1/approvals/config?offset=0");setPage(0);setData(result);setDraft(structuredClone(published.config));
    setVersion(await api<PolicyDefinition>(token,"/v1/approvals/policies/"+published.id));
  }catch(e){setError(errorText(e));}finally{setBusy(false);}
 }
 if(!data||!draft)return <section className="panel">{error?<p role="alert" className="notice error">{error}</p>:<p>Загрузка матрицы…</p>}</section>;
 const rule=draft.rules[type]??draft.rules.REQUIREMENTS;
 return <><header className="page-heading"><div><span className="eyebrow">Управление инженерным процессом</span><h1>Настройки согласований</h1><p>DMN, BPMN, роли, сроки и история опубликованных политик.</p></div></header>
   <section className="panel"><div className="panel-heading"><h2>Активная политика</h2>{data.active?<span className="status complete">Редакция {data.active.version}</span>:<span className="status blocked">Не опубликована</span>}</div>
     <p className="muted">{data.active?"Новые истории закрепляются за этой редакцией. Существующие меняются только явно.":"До публикации матрицы запуск новой истории заблокирован."}</p>
     {data.active&&<p className="mono tiny wrap">{data.active.sha256}</p>}{error&&<p role="alert" className="notice error">{error}</p>}
   </section>
   <form onSubmit={publish} className="approval-config-form">
   <section className="panel"><h2>Назначения сотрудников</h2><p className="muted">Права предоставляются доверенной конфигурацией IAM/пилота. Здесь назначаются только уже уполномоченные люди.</p>
    <div className="approval-assignments">{data.roles.map(role=><label key={role}>{name(role)}<select disabled={!admin||busy} value={draft.assignees[role]??""} onChange={e=>{const next={...draft.assignees};if(e.target.value)next[role]=e.target.value;else delete next[role];setDraft({...draft,assignees:next});}}>
      <option value="">Не назначен</option>{Object.entries(data.directory).filter(([,roles])=>roles.includes(role)).map(([actor])=><option key={actor} value={actor}>{actor}</option>)}</select></label>)}</div>
   </section>
   <section className="panel"><h2>Матрица DMN</h2><div className="table-scroll"><table><thead><tr><th>Артефакт</th><th>Владелец</th><th>Обязательные согласующие</th><th>Маршрут</th><th>Срок</th></tr></thead><tbody>{Object.entries(draft.rules).map(([key,r])=><tr key={key} className={key===type?"approval-selected":""}><td><button type="button" className="text-button" onClick={()=>setType(key)}>{artifactNames[key]??key}</button></td><td>{name(r.owner)}</td><td>{r.reviewers.map(name).join(", ")}{r.architectureReviewer&&<small>+ архитектор по влиянию</small>}{r.externalReviewer&&<small>+ ИБ по внешнему согласованию</small>}{r.securityReviewer&&<small>+ ИБ по влиянию на безопасность</small>}</td><td>{r.mode==="PARALLEL"?"Параллельно":"Последовательно"}</td><td>{r.dueHours} ч</td></tr>)}</tbody></table></div></section>
   <div className="approval-editor-grid"><section className="panel"><RuleEditor type={type} rule={rule} min={data.defaults[type]} roles={data.roles} disabled={!admin||busy} onChange={value=>setDraft({...draft,rules:{...draft.rules,[type]:value}})}/></section>
    <section className="panel"><h2>Предпросмотр BPMN</h2><label className="check"><input type="checkbox" checked={arch} onChange={e=>setArch(e.target.checked)}/> Архитектурное влияние</label><label className="check"><input type="checkbox" checked={external} onChange={e=>setExternal(e.target.checked)}/> Внешнее согласование</label><label className="check"><input type="checkbox" checked={security} onChange={e=>setSecurity(e.target.checked)}/> Влияние на безопасность</label><RouteDiagram route={previewRoute(type,rule,arch,external,security)} assignments={draft.assignees}/></section></div>
   {admin&&<div className="actions"><button type="button" disabled={busy} onClick={()=>setDraft(structuredClone(data.active?.config??{rules:data.defaults,assignees:{}}))}>Сбросить изменения</button><button className="primary" disabled={busy}>Опубликовать новую редакцию</button></div>}
   </form>
   <section className="panel"><h2>История версий</h2>{data.versions.map(v=><div className="approval-rule-row" key={v.id}><div><strong>Редакция {v.version}</strong><small>{v.author} · {new Date(v.createdAt).toLocaleString("ru-RU")}</small></div><button disabled={busy} onClick={()=>void readVersion(v.id)}>Открыть</button></div>)}
    <div className="pagination"><button disabled={page===0} onClick={()=>setPage(x=>Math.max(0,x-50))}>Назад</button><button disabled={data.versions.length<50} onClick={()=>setPage(x=>x+50)}>Далее</button></div>
    {version&&<><h3>Опубликованная редакция {version.policy.version}</h3><p className="mono tiny wrap">{version.policy.sha256}</p><div className="actions">{admin&&<button disabled={busy} onClick={()=>setDraft(structuredClone(version.policy.config))}>Использовать как основу новой редакции</button>}<select value={xml} onChange={e=>setXml(e.target.value as typeof xml)}><option value="dmn">DMN</option><option value="parallelBpmn">BPMN: параллельно</option><option value="sequentialBpmn">BPMN: последовательно</option></select><button onClick={()=>download("approval-v"+version.policy.version+(xml==="dmn"?".dmn":xml+".bpmn"),version[xml])}>Скачать XML</button></div><pre className="approval-xml">{version[xml]}</pre></>}
   </section>
 </>;
}
function Events({events,onOpen}:{events:Event[];onOpen?:(id:string)=>void}){
 const names:Record<string,string>={BOUND:"Закреплена политика",CREATED:"Раунд создан",ASSIGNED:"Назначено",DECISION:"Решение",DELEGATED:"Делегировано",REMINDER:"Напоминание",ESCALATED:"Эскалация",INVALIDATED:"Решение утратило актуальность",REUSED_IDENTICAL:"Повторно использована тождественная редакция",IDENTICAL_REVISION:"Та же редакция",REBOUND:"Политика изменена",CLASSIFIED:"Классификация ИБ изменена",SUPERSEDED:"Раунд отменён",REWORK:"На доработку",REJECT:"Отклонено"};
 return <>{events.length===0&&<p className="muted">Записей пока нет.</p>}{events.map(event=><article className="note" key={event.id}><div className="note-header"><strong>{names[event.kind]??event.kind}</strong><time>{new Date(event.createdAt).toLocaleString("ru-RU")}</time></div><small>{event.actor}{event.recipient?" → "+event.recipient:""}</small>{Object.entries(event.details).map(([key,value])=><p className="tiny wrap plain" key={key}>{key}: {typeof value==="string"?value:JSON.stringify(value)}</p>)}{onOpen&&<button className="text-button" onClick={()=>onOpen(event.runId)}>Открыть историю</button>}</article>)}</>;
}
export function ApprovalInbox({token,onOpen}:{token:string;onOpen:(id:string,tab?:string)=>void}){
 const [offset,setOffset]=useState(0),[eventOffset,setEventOffset]=useState(0),[refresh,setRefresh]=useState(0);
 const view=usePoll<InboxView>(token,"/v1/approvals/inbox?offset="+offset+"&eventOffset="+eventOffset,refresh);
 const [reviewOffset,setReviewOffset]=useState(0);
 const reviews=usePoll<{rows:{runId:string;storyId:string;attempt:number}[];hasNext:boolean}>(token,"/v1/approvals/reviews?offset="+reviewOffset,refresh);
 return <><section className="panel"><div className="panel-heading"><h2>Мои задания на первичное ревью ТЗ</h2></div>
 {reviews.error?<p role="alert" className="notice error">{reviews.error}</p>:reviews.data?.rows.length?reviews.data.rows.map(row=><article className="note" key={row.runId}><strong>{row.storyId} · постановка, редакция {row.attempt}</strong><p>Проверьте, дополните или верните агенту.</p><button className="primary" onClick={()=>onOpen(row.runId,"artifacts")}>Открыть постановку</button></article>):<p className="muted">Нет назначенных первичных ревью.</p>}
 <div className="pagination"><button disabled={reviewOffset===0} onClick={()=>setReviewOffset(x=>Math.max(0,x-30))}>Назад</button><button disabled={!reviews.data?.hasNext} onClick={()=>setReviewOffset(x=>x+30)}>Далее</button></div></section>
 <section className="panel"><div className="panel-heading"><h2>Мои задания на согласование</h2><button onClick={()=>setRefresh(x=>x+1)}>Обновить</button></div>
 {view.error?<p role="alert" className="notice error">{view.error}</p>:!view.data?<p>Загрузка…</p>:view.data.rows.length===0?<p className="muted">Нет назначенных актуальных задач.</p>:<div className="table-scroll"><table><thead><tr><th>Артефакт</th><th>Роль</th><th>Срок</th><th>Действие</th></tr></thead><tbody>{view.data.rows.map(({runId,round,slot})=><tr key={slot.taskId}><td>{artifactNames[round.revision.unit.type]}<small className="mono">{round.revision.revisionSha256.slice(0,16)}…</small></td><td>{name(slot.role)}</td><td>{slot.dueAt?new Date(slot.dueAt).toLocaleString("ru-RU"):"—"}{slot.escalated&&<small>Эскалировано</small>}</td><td><button onClick={()=>onOpen(runId)}>Рассмотреть</button></td></tr>)}</tbody></table></div>}
 <div className="pagination"><button disabled={offset===0} onClick={()=>setOffset(x=>Math.max(0,x-30))}>Назад</button><button disabled={!view.data?.hasNext} onClick={()=>setOffset(x=>x+30)}>Далее</button></div></section>
 <section className="panel"><h2>Назначения, напоминания и эскалации</h2><Events events={view.data?.notifications??[]} onOpen={onOpen}/><div className="pagination"><button disabled={eventOffset===0} onClick={()=>setEventOffset(x=>Math.max(0,x-100))}>Назад</button><button disabled={(view.data?.notifications.length??0)<100} onClick={()=>setEventOffset(x=>x+100)}>Далее</button></div></section></>;
}
function TaskActions({token,me,runId,round,slot,view,onChanged}:{token:string;me:Identity;runId:string;round:Round;slot:Slot;view:RunApprovalView;onChanged:()=>void}){
 const [comment,setComment]=useState(""),[external,setExternal]=useState(""),[decision,setDecision]=useState("APPROVE"),[target,setTarget]=useState(""),[reason,setReason]=useState(""),[busy,setBusy]=useState(false),[error,setError]=useState("");
 const assigned=slot.assignee===me.id&&me.permissions.includes("approve:"+slot.role);
 const escalate=slot.escalated&&view.pinnedPolicy?.config.assignees[round.route.escalationRole]===me.id&&me.permissions.includes("approve:"+round.route.escalationRole);
 const canDelegate=round.route.delegation&&(assigned||escalate||me.permissions.includes("approval:admin"));
 if(view.workflowCurrent===false||view.approvalPhase==="REVIEW"||!view.synchronized||view.runStatus!=="WAITING_HUMAN"||slot.status!=="PENDING"||!slot.taskId||(!assigned&&!canDelegate))return null;
 const path="/v1/approvals/runs/"+runId+"/tasks/"+slot.taskId;
 const externalRequired=round.route.externalEvidence&&round.route.owner===slot.role&&decision==="APPROVE";
 async function act(e:FormEvent,kind:"decision"|"delegate"){
  e.preventDefault();if(!window.confirm(kind==="decision"?"Подтверждаете решение по указанной редакции?":"Подтверждаете делегирование?"))return;
  setBusy(true);setError("");try{
    await api(token,path+"/"+kind,{revisionSha256:round.revision.revisionSha256,...(kind==="decision"?{decision,comment,...(externalRequired?{externalRef:external}:{})}:{assignee:target,reason})});
    onChanged();
  }catch(e){setError(errorText(e));}finally{setBusy(false);}
 }
 return <div className="approval-task-actions">{error&&<p role="alert" className="notice error">{error}</p>}
 {assigned&&<form className="form-grid" onSubmit={e=>void act(e,"decision")}><label>Ваше решение<select value={decision} onChange={e=>setDecision(e.target.value)}><option value="APPROVE">Согласовать / утвердить</option><option value="REWORK">На доработку</option><option value="REJECT">Отклонить</option></select></label>
  <label>Комментарий<textarea rows={2} maxLength={1500} required={decision!=="APPROVE"} value={comment} onChange={e=>setComment(e.target.value)}/></label>
  {externalRequired&&<label>Ссылка на подтверждение из внешнего контура<input required maxLength={300} value={external} onChange={e=>setExternal(e.target.value)}/></label>}
  <button className="primary" disabled={busy}>Зафиксировать решение</button></form>}
 {canDelegate&&<details><summary>Делегировать / переназначить</summary><form className="form-grid" onSubmit={e=>void act(e,"delegate")}><label>Уполномоченный сотрудник<select required value={target} onChange={e=>setTarget(e.target.value)}><option value="">Выбрать</option>{Object.entries(view.directory).filter(([actor,roles])=>actor!==slot.assignee&&roles.includes(slot.role)&&!round.slots.some(s=>s.role!==slot.role&&(s.assignee===actor||s.original===actor))).map(([actor])=><option key={actor}>{actor}</option>)}</select></label><label>Причина<input required maxLength={1000} value={reason} onChange={e=>setReason(e.target.value)}/></label><button disabled={busy||!target||!reason.trim()}>Передать задачу</button></form></details>}
 </div>;
}
/** Карточка индивидуальных согласований: точная редакция, актуальный статус, зависимости, история. */
export function RunApprovals({token,me,details,onChanged}:{token:string;me:Identity;details:Details;onChanged:()=>void}){
 const id=details.summary.id;
 const [refresh,setRefresh]=useState(0),[offset,setOffset]=useState(0),[historic,setHistoric]=useState(false),[reason,setReason]=useState(""),[classificationReason,setClassificationReason]=useState(""),[busy,setBusy]=useState(false),[error,setError]=useState("");
 const result=usePoll<RunApprovalView>(token,"/v1/approvals/runs/"+id+"?offset="+offset,refresh);
 const view=result.data;
 function changed(){setRefresh(x=>x+1);onChanged();}
 async function sync(){setBusy(true);setError("");try{await api(token,"/v1/approvals/runs/"+id+"/sync",{});changed();}catch(e){setError(errorText(e));}finally{setBusy(false);}}
 async function rebind(e:FormEvent){e.preventDefault();if(!view?.activePolicyId||!view.stored||!window.confirm("Сменить политику и аннулировать действующие согласования?"))return;setBusy(true);setError("");try{await api(token,"/v1/approvals/runs/"+id+"/rebind",{expectedVersion:details.summary.version,expectedApprovalVersion:view.stored.version,policyId:view.activePolicyId,reason});setReason("");changed();}catch(e){setError(errorText(e));}finally{setBusy(false);}}
 async function classify(e:FormEvent){e.preventDefault();if(!view?.stored||!window.confirm("Изменить классификацию и пересчитать затронутые согласования?"))return;setBusy(true);setError("");try{await api(token,"/v1/approvals/runs/"+id+"/classify",{expectedVersion:details.summary.version,expectedApprovalVersion:view.stored.version,securityImpact:!view.stored.state.securityImpact,reason:classificationReason});setClassificationReason("");changed();}catch(e){setError(errorText(e));}finally{setBusy(false);}}
 const state=view?.stored?.state;const currentIds=new Set(Object.values(state?.activeKeys??{}));const current=(state?.rounds??[]).filter(r=>currentIds.has(r.id));
 return <><section className="panel"><div className="panel-heading"><h2>Индивидуальные согласования</h2><button disabled={busy||details.workflowCurrent===false} onClick={()=>void sync()}>Актуализировать</button></div>
 {result.error&&<p className="notice error" role="alert">{result.error}</p>}{error&&<p className="notice error" role="alert">{error}</p>}
 {view?<><p>Политика: <strong>{view.pinnedPolicy?"редакция "+view.pinnedPolicy.version:"Не закреплена"}</strong> · {current.filter(r=>r.status==="APPROVED").length} из {current.length} актуальных артефактов утверждено.</p>{(!view.synchronized||view.runVersion!==details.summary.version)&&<p className="notice">Инженерный снимок изменился. До синхронизации решения недоступны.</p>}{!state&&<p className="muted">Раунды ещё не созданы. Нужна опубликованная политика и проверенные материалы.</p>}
 {(view.approvalPhase===undefined||["STORY","GATE"].includes(view.approvalPhase))&&me.permissions.includes("approval:admin")&&view.runStatus==="WAITING_HUMAN"&&view.activePolicyId&&view.activePolicyId!==state?.policyId&&state&&<form className="form-grid" onSubmit={rebind}><label>Причина перевода на актуальную политику<input required maxLength={1000} value={reason} onChange={e=>setReason(e.target.value)}/></label><button disabled={busy||!reason.trim()}>Применить новую политику к истории</button></form>}
 {state&&<p>Влияние на безопасность: <strong>{state.securityImpact?"Есть / не исключено":"Обоснованно исключено"}</strong></p>}
 {state&&(view.approvalPhase===undefined||["STORY","GATE"].includes(view.approvalPhase))&&view.runStatus==="WAITING_HUMAN"&&details.summary.stage==="DESIGN"&&(me.permissions.includes("approve:architect")||me.permissions.includes("approve:security"))&&<form className="form-grid" onSubmit={classify}><label>Обоснование изменения классификации<input required maxLength={1000} value={classificationReason} onChange={e=>setClassificationReason(e.target.value)}/></label><button disabled={busy||!classificationReason.trim()||view.runVersion!==details.summary.version}>{state.securityImpact?"Исключить влияние на ИБ":"Подтвердить наличие влияния на ИБ"}</button></form>}
 <label className="check"><input type="checkbox" checked={historic} onChange={e=>setHistoric(e.target.checked)}/> Показать устаревшие раунды</label></>:<p>Загрузка…</p>}
 </section>
 {view&&state&&(historic?state.rounds:current).map(round=>{const active=currentIds.has(round.id);const unit=round.revision.unit;const draft=details.history.find(d=>d.stepId===unit.stepId&&d.attempt===unit.attempt);return <section className="panel approval-round" key={round.id}>
  <div className="panel-heading"><div><span className="eyebrow">{unit.key} · попытка {unit.attempt||"история"}</span><h2>{artifactNames[unit.type]??unit.type}</h2></div><Stamp status={active?round.status:"SUPERSEDED"}/></div>
  <p className="mono tiny wrap">Редакция: {round.revision.revisionSha256}</p><p className="mono tiny wrap">Содержание: {unit.contentSha256}</p><p className="mono tiny wrap">Маршрут: {unit.routeSha256}</p><p className="tiny muted">Зависимости: {unit.dependencies.join(", ")||"—"}</p>
  <details><summary>Просмотр артефакта и оригинала</summary>{unit.stepId==="story"?<SafeMarkdown content={details.story}/>:draft?<><TypedArtifact draft={draft}/><details><summary>Исходный JSON пакета</summary><pre>{draft.content}</pre></details></>:<p>Редакция недоступна.</p>}</details>
  {active&&draft&&unit.type==="REQUIREMENTS"&&canEditRequirements(me,details,draft)&&view.pinnedPolicy?.config.assignees.analyst===me.id&&
    <RequirementsEditor key={draft.sha256+":"+details.summary.version} token={token} details={details} draft={draft} onChanged={changed}/>}
  <details><summary>Маршрут BPMN и сроки</summary><RouteDiagram route={round.route} assignments={view.pinnedPolicy?.config.assignees??{}} round={round}/></details>
  {round.externalRef&&<p className="notice plain">Внешнее подтверждение: {round.externalRef}</p>}
  {round.slots.map(slot=><div key={slot.role} className="approval-slot"><div className="approval-rule-row"><div><strong>{name(slot.role)}{slot.role===round.route.owner?" · утверждающий":""}</strong><small>{slot.assignee}{slot.original!==slot.assignee?" (передано от "+slot.original+")":""}</small></div><Stamp status={slot.status}/><span className="tiny muted">{slot.dueAt?new Date(slot.dueAt).toLocaleString("ru-RU"):"Срок после назначения"}{slot.escalated&&<small>Эскалировано</small>}</span></div>{active&&view.runVersion===details.summary.version&&<TaskActions token={token} me={me} runId={id} round={round} slot={slot} view={view} onChanged={changed}/>}</div>)}
 </section>;})}
 <section className="panel"><h2>Журнал согласований</h2><Events events={view?.events??[]}/><div className="pagination"><button disabled={offset===0} onClick={()=>setOffset(x=>Math.max(0,x-100))}>Назад</button><button disabled={(view?.events.length??0)<100} onClick={()=>setOffset(x=>x+100)}>Далее</button></div></section></>;
}
