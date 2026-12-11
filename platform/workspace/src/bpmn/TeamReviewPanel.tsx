import {useEffect,useState} from "react";
import {errorText} from "../api";
import {SafeMarkdown} from "../Artifacts";
import type {AuthoringConnection} from "./authoring-api";
import * as R from "./runtime-api";
import {agentRoles} from "./runtime-work";

type Finding={target:string;severity:string;observation:string;recommendation:string};
type Opinion={role:string;summary:string;artifactSha256:string;findings:Finding[]};
const roles:Record<string,string>={architect:"Цифровой архитектор",qa:"Цифровой QA",analyst:"Цифровой аналитик",lead:"Цифровой ИТ-лид",developer:"Цифровой разработчик",sdet:"Цифровой SDET",devops:"Цифровой DevOps",operations:"Цифровое сопровождение"};
const severities:Record<string,string>={BLOCKER:"Критично",MAJOR:"Существенно",MINOR:"Уточнение",QUESTION:"Открытый вопрос"};
function readOpinion(w:R.Work):Opinion|null{
 if(!["agent.review","collective.review"].includes(w.operation)||w.state!=="COMPLETE"||typeof w.result.opinion!=="string")return null;
 try{
  const o=JSON.parse(w.result.opinion);
  if(!["sdd-peer-review-1","sdd-collective-opinion-1"].includes(o.schemaVersion)||!agentRoles.includes(o.role)||typeof o.summary!=="string"||
   !/^[a-f0-9]{64}$/.test(o.artifactSha256)||!Array.isArray(o.findings)||
   o.findings.some((f:Finding)=>!f||typeof f.target!=="string"||typeof f.observation!=="string"||typeof f.recommendation!=="string"||!Object.hasOwn(severities,f.severity)))return null;
  return o;
 }catch{return null;}
}
function OpinionCard({opinion,own=false}:{opinion:Opinion;own?:boolean}){
 return <article className={"team-opinion"+(own?" own":"")}>
  <header><span className="team-opinion-icon" aria-hidden>{opinion.role==="architect"?"⌘":"✓"}</span><div><strong>{roles[opinion.role]}</strong>{own&&<small>Ваш цифровой двойник</small>}</div><span className="team-opinion-count">{opinion.findings.length} замечаний</span></header>
  <SafeMarkdown content={opinion.summary}/>
  {opinion.findings.length===0?<p className="muted tiny">Замечаний в заключении нет. Это не заменяет проверку человеком.</p>:opinion.findings.map((f,i)=><div className="team-finding" key={i}>
    <div><strong>{severities[f.severity]}</strong><small>{f.target==="DOCUMENT"?"Документ целиком":f.target}</small></div>
    <SafeMarkdown content={f.observation}/><p className="muted tiny">Рекомендация</p><SafeMarkdown content={f.recommendation}/>
  </div>)}
  <details><summary>Привязка к редакции</summary><code className="wrap">{opinion.artifactSha256}</code></details>
 </article>;
}
export function TeamOpinions({work,raw,role}:{work:R.Work[];raw:string;role:string}){
 const latest=new Map<string,Opinion>();
 for(const w of work)if(w.inputs.artifact===raw){const opinion=readOpinion(w);if(opinion)latest.set(opinion.role,opinion);}
 const own=latest.get(role),others=[...latest.values()].filter(o=>o.role!==role);
 if(!latest.size)return <section className="artifact-document"><h3>Заключения цифровых специалистов</h3><p className="muted">Для этой редакции ещё нет заключений. Они не заменяются заключениями по старому ТЗ.</p></section>;
 return <section className="artifact-document team-opinions">
   <span className="eyebrow">Командное ревью</span><h2>Заключения по этой редакции артефакта</h2>
   <p className="muted tiny">Независимые рекомендации. Не являются формальной проверкой или решением человека.</p>
   {own&&<OpinionCard opinion={own} own/>}
   {others.map(o=><OpinionCard key={o.role} opinion={o}/>)}
 </section>;
}
export function StoredOpinion({work}:{work:R.Work}){const o=readOpinion(work);return o?<OpinionCard opinion={o}/>:null;}
export function TwinConsultation({connection,runId,work,role,teamRoles,busy,onBusy,onApplied}:{connection:AuthoringConnection;runId:string;work:R.Work;role:string;teamRoles:string[];busy:boolean;onBusy:(busy:boolean)=>void;onApplied:(row:R.Detail)=>void}){
 const [open,setOpen]=useState(false),[rows,setRows]=useState<R.Consultation[]>([]),[question,setQuestion]=useState(""),[loading,setLoading]=useState(false),[error,setError]=useState("");
 const ownAvailable=agentRoles.includes(role);
 const [teamMode,setTeamMode]=useState(!ownAvailable);
 const tail=rows.slice(-teamRoles.length),last=tail.at(-1);
 const completeRound=teamRoles.length>0&&tail.length===teamRoles.length&&!!last&&tail.every((r,i)=>r.role===teamRoles[i]&&r.state==="COMPLETE"&&r.question===last.question&&r.artifactSha256===last.artifactSha256&&r.evidence.mode==="TEAM_DISCUSSION");
 const apply=async()=>{
  if(!completeRound||!last||loading||busy||!window.confirm("Передать итог обсуждения ответственному двойнику для новой редакции артефакта? Текущее задание будет возвращено на доработку."))return;
  setLoading(true);onBusy(true);setError("");
  try{onApplied(await R.applyDiscussion(connection,runId,work.taskId,work.inputSha256,last.id));}catch(e){setError(errorText(e));}finally{setLoading(false);onBusy(false);}
 };
 const refresh=async()=>{setLoading(true);setError("");try{setRows(await R.consultations(connection,runId,work.taskId,work.inputSha256));}catch(e){setError(errorText(e));}finally{setLoading(false);}};
 useEffect(()=>{if(open)void refresh();},[open,runId,work.taskId,work.inputSha256]);
 const send=async()=>{
  if(loading||busy||!question.trim())return;
  const targets=teamMode?teamRoles:[role];
  if(rows.length+targets.length>12)return;
  setLoading(true);onBusy(true);setError("");
  try{
   for(const target of targets){
    const row=await R.consult(connection,runId,work.taskId,work.inputSha256,crypto.randomUUID(),question.trim(),target,teamMode);
    setRows(old=>[...old.filter(r=>r.id!==row.id),row]);
    if(row.state!=="COMPLETE"){setError("Ответ "+(roles[target]??target)+" не подтверждён: "+String(row.evidence.failureCode??row.state)+". Обсуждение остановлено. Автоматического повтора нет.");return;}
   }
   setQuestion("");
  }catch(e){setError(errorText(e)+" Проверьте историю диалога перед повторным вопросом.");}
  finally{setLoading(false);onBusy(false);}
 };
 return <section className="artifact-document twin-consultation">
  <div className="panel-heading"><div><span className="eyebrow">Консультация</span><h3>Обсудить с двойником</h3><p className="muted tiny">{ownAvailable?roles[role]??role:"Команда специалистов"} · та же редакция артефакта и закреплённые знания</p></div><button type="button" aria-expanded={open} onClick={()=>setOpen(x=>!x)}>{open?"Свернуть":"Открыть диалог"}</button></div>
  {open&&<>
   <p className="muted tiny">Вопросы и ответы сохраняются в задании. Двойник не меняет документ и не принимает решения за вас.</p>
   <div className="consult-turns">{rows.map(row=><article key={row.id}><div className="consult-question"><strong>{row.evidence.mode==="TEAM_DISCUSSION"&&row.role!=="architect"?"Тема обсуждения":"Ваш вопрос"}</strong><p>{row.question}</p></div><div className="consult-answer"><strong>{roles[row.role]??row.role}</strong>{row.state==="COMPLETE"?<SafeMarkdown content={row.answer}/>:<p>{row.state==="CLAIMED"?"Запрос начат, ответ ещё не подтверждён":"Ответ не подтверждён · "+String(row.evidence.failureCode??"unknown")}</p>}</div></article>)}</div>
   {error&&<p className="notice error" role="alert">{error}</p>}
   <div className="actions">{ownAvailable&&<button type="button" aria-pressed={!teamMode} disabled={loading} onClick={()=>setTeamMode(false)}>Свой двойник</button>}<button type="button" aria-pressed={teamMode} disabled={loading} onClick={()=>setTeamMode(true)}>Обсуждение команды</button></div>
   {teamMode&&<p className="muted tiny">{teamRoles.map(r=>roles[r]??r).join(" → ")}. Последний участник — ответственный владелец, получает ответы остальных и формирует итог.</p>}
   <label>Вопрос по артефакту<textarea rows={3} maxLength={1500} disabled={loading||busy} value={question} onChange={e=>setQuestion(e.target.value)} placeholder="Например: какие ограничения необходимо уточнить в REQ_...?" /></label>
   {completeRound&&<div className="review-delta"><strong>Итог обсуждения сформирован владельцем</strong><p>Передать его в реальную доработку, затем автоматически проверить новую редакцию и определить согласующих.</p><button type="button" className="primary" disabled={loading||busy} onClick={()=>void apply()}>Учесть обсуждение и отправить на доработку</button></div>}
   <div className="actions"><button className="primary" disabled={loading||busy||!question.trim()||rows.length+(teamMode?teamRoles.length:1)>12} onClick={()=>void send()}>{loading?"Получаем ответ…":teamMode?"Обсудить командой":"Отправить вопрос"}</button><button disabled={loading} onClick={()=>void refresh()}>Обновить историю</button><small>{rows.length}/12 модельных ответов в задании</small></div>
  </>}
 </section>;
}


/** Read actual completed work and receipts. Never generate a fictional discussion. */
export function AgentExchange({work,onFocus}:{work:R.Work[];onFocus:(id:string)=>void}){
 const rows=work.filter(w=>w.state==="COMPLETE"&&["agent.review","agent.integrate","review.plan","collective.review","collective.integrate","collective.plan"].includes(w.operation));
 if(!rows.length)return null;
 return <details className="artifact-document agent-exchange"><summary><strong>Взаимодействие цифровых двойников ({rows.length} операций)</strong></summary>
  <p className="muted tiny">Фактические заключения, решение о доработке и передача замечаний. Исторические независимые заключения не являются диалогом.</p>
  {rows.map(w=>{const m=w.result._sdd as Record<string,unknown>|undefined;const role=String(m?.role??"");
    const refs=Array.isArray(m?.peerReviewTaskIds)?m.peerReviewTaskIds:Array.isArray(m?.reviewTaskIds)?m.reviewTaskIds:Array.isArray(m?.receivedOpinionTaskIds)?m.receivedOpinionTaskIds:[];
    return <article className="agent-exchange-row" key={w.taskId}><strong>{["agent.review","collective.review"].includes(w.operation)?roles[role]??role:["agent.integrate","collective.integrate"].includes(w.operation)?(roles[role]??role)+" · итоговая редакция":"Оркестратор · решение по заключениям"}</strong>
    {["agent.review","collective.review"].includes(w.operation)&&<><small>{m?.reusedOpinionTaskId?"Повторно использовано ранее полученное заключение":"Получено заключение модели"}</small><StoredOpinion work={w}/></>}
    {["review.plan","collective.plan"].includes(w.operation)&&<p>{w.result.reviewAction==="INTEGRATE"?"Передать замечания аналитику":"Передать на решение человека"} · замечаний для автоматической обработки: {String(m?.actionable??"—")}</p>}
    {["agent.integrate","collective.integrate"].includes(w.operation)&&<p>Владелец получил замечания коллег и вернул редакцию. {(m?.inference as Record<string,unknown>|undefined)?.changedTargets instanceof Array?"Изменены: "+((m?.inference as Record<string,unknown>).changedTargets as string[]).join(", "):""}</p>}
    {refs.length>0&&<div className="actions">{refs.filter(x=>typeof x==="string").map((id,i)=><button type="button" key={id} onClick={()=>onFocus(id)}>Входное сообщение / результат {i+1}</button>)}</div>}
    </article>;
  })}
 </details>;
}


type Issue={id:string;sourceTaskId:string;from:string;to:string;target:string;severity:string;observation:string;recommendation:string};
type Resolution={id:string;status:string;rationale:string};
const resolutionLabels:Record<string,string>={APPLIED:"Правка внесена",REJECTED:"Возражение владельца",OPEN:"Открытый вопрос"};
export function CollectiveResults({work,raw,type,policy}:{work:R.Work[];raw:string;type:string;policy:string}){
 const meta=(w:R.Work)=>w.result._sdd as Record<string,unknown>|undefined;
 const plan=work.filter(w=>w.operation==="collective.plan"&&w.state==="COMPLETE"&&w.inputs.artifact===raw&&meta(w)?.artifactType===type&&meta(w)?.collectivePolicy===policy).at(-1);
 const current=plan&&Array.isArray(meta(plan)?.issues)?meta(plan)!.issues as Issue[]:[];
 const rounds=work.filter(w=>w.operation==="collective.integrate"&&w.state==="COMPLETE"&&meta(w)?.artifactType===type&&meta(w)?.collectivePolicy===policy);
 const latest=rounds.at(-1);
 const issues=latest&&Array.isArray(meta(latest)?.issues)?meta(latest)!.issues as Issue[]:[];
 const inference=latest?meta(latest)?.inference as Record<string,unknown>|undefined:undefined;
 const answers=Array.isArray(inference?.resolutions)?inference.resolutions as Resolution[]:[];
 const count=current.filter(i=>i.severity==="BLOCKER").length;
 return <section className="artifact-document collective-results"><div className="panel-heading"><div><span className="eyebrow">Коллективная подготовка</span><h2>Итог работы команды</h2><p className="muted tiny">Ответственный: {roles[policy.split(";")[0]]??policy.split(";")[0]}. Материалы и замечания закреплены за редакцией.</p></div></div>
 {plan?<p>{current.length?current.length+" замечаний по текущей редакции; "+count+" блокирующих":"По текущей редакции замечаний нет."} {current.length>0&&"Требуется профессиональное решение человека, не автоматическое согласование."}</p>:<p className="muted">Итоговый раунд для этой редакции ещё не завершён.</p>}
 {current.length>0&&<div className={count?"notice error":"notice"}><strong>Вопросы к текущей редакции</strong>{current.map(i=><article key={i.id} className="team-finding"><div><strong>{roles[i.from]??i.from} → {roles[i.to]??i.to}</strong><small>{i.target} · {severities[i.severity]??i.severity}</small></div><SafeMarkdown content={i.observation}/><SafeMarkdown content={i.recommendation}/></article>)}</div>}
 {latest&&<details><summary>Как владелец обработал замечания предыдущего раунда ({answers.length})</summary>{issues.map(i=>{const a=answers.find(x=>x.id===i.id);return <article className="team-finding" key={i.id}><div><strong>{roles[i.from]??i.from} → {roles[i.to]??i.to}</strong><small>{i.target}</small></div><SafeMarkdown content={i.observation}/><p><strong>{a?resolutionLabels[a.status]??a.status:"Ответ не подтверждён"}</strong></p>{a&&<SafeMarkdown content={a.rationale}/>}</article>;})}<p className="muted tiny">Ответ владельца не заменяет проверку по новой редакции. История сохраняет точные исходные замечания.</p></details>}
 </section>;
}
