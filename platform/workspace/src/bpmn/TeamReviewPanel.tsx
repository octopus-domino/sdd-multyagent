import {technicalGroups,priorAnswer,decisionModel,decisionFeedback,failureMessage,readableAnswer,nextTurn,type Issue} from "./decision-model";
import {consolidate,difference,type Resolution} from "./decision-consolidation";
import {parseArtifact} from "./artifact-document";
import "./decisions.css";
import {useEffect,useState} from "react";
import {ApiFailure,errorText} from "../api";
import {Names,Readable} from "./GraphReader";
import type {AuthoringConnection} from "./authoring-api";
import * as R from "./runtime-api";
import {reviewRounds} from "./story-context";
import {artifactNames,roles as roleNames} from "./RuntimeRoute";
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
  <Readable content={opinion.summary}/>
  {opinion.findings.length===0?<p className="muted tiny">Замечаний в заключении нет. Это не заменяет проверку человеком.</p>:opinion.findings.map((f,i)=><div className="team-finding" key={i}>
    <div><strong>{severities[f.severity]}</strong><small>{f.target==="DOCUMENT"?"Документ целиком":f.target}</small></div>
    <Readable content={f.observation}/><p className="muted tiny">Рекомендация</p><Readable content={f.recommendation}/>
  </div>)}
  <details className="artifact-technical"><summary>Привязка к редакции</summary><code className="wrap">{opinion.artifactSha256}</code></details>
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
function diagnostic(code:unknown){
 const value=String(code??"unknown");
 return failureMessage(value)+" ("+value+")";
}
function Conversation({rows,teamRoles}:{rows:R.Consultation[];teamRoles:string[]}){
 const threads:R.Consultation[][]=[];
 for(const row of rows){
  const thread=threads.at(-1),prev=thread?.at(-1);
  if(thread&&prev&&prev.state==="COMPLETE"&&prev.evidence.mode==="TEAM_DISCUSSION"&&row.evidence.mode==="TEAM_DISCUSSION"&&
     row.question===prev.question&&row.artifactSha256===prev.artifactSha256&&teamRoles.indexOf(row.role)===teamRoles.indexOf(prev.role)+1){
   thread.push(row);
  }else threads.push([row]);
 }
 return <div className="conversation">{threads.map((thread,index)=>{
  const team=thread[0].evidence.mode==="TEAM_DISCUSSION";
  const owner=team&&thread.length===teamRoles.length&&thread.at(-1)?.state==="COMPLETE"?thread.at(-1):undefined;
  const reply=(row:R.Consultation)=><article className={"reply"+(row===owner?" synthesis":"")} key={row.id}>
   <header>{row===owner?"Итог команды · ":""}{roles[row.role]??row.role}</header>
   {row.state==="COMPLETE"?<Readable content={readableAnswer(row.answer)}/>:<p>{row.state==="CLAIMED"?"Запрос отправлен, ожидаем ответ":diagnostic(row.evidence.failureCode)}</p>}
  </article>;
  const body=<>
   <div className="thread-question"><strong>{team?"Вопрос команде":"Ваш вопрос"}</strong><p>{thread[0].question}</p></div>
   {owner?<>{reply(owner)}<details><summary>Как обсуждали вопрос · {thread.length-1} ответов</summary>{thread.slice(0,-1).map(reply)}</details></>:thread.map(reply)}
  </>;
  return index===threads.length-1?<div key={thread[0].id}>{body}</div>:<details key={thread[0].id}><summary>{thread[0].question.slice(0,100)}{thread[0].question.length>100?"…":""}</summary>{body}</details>;
 })}</div>;
}
export function TwinConsultation({topic,connection,runId,work,role,teamRoles,busy,onBusy,onApplied}:{topic?:{task:string;text:string};connection:AuthoringConnection;runId:string;work:R.Work;role:string;teamRoles:string[];busy:boolean;onBusy:(busy:boolean)=>void;onApplied:(row:R.Detail)=>void}){
 const [open,setOpen]=useState(false),[rows,setRows]=useState<R.Consultation[]>([]),[question,setQuestion]=useState(""),[loading,setLoading]=useState(false),[error,setError]=useState("");
 const ownAvailable=agentRoles.includes(role);
 const [teamMode,setTeamMode]=useState(!ownAvailable);
 useEffect(()=>{
  if(!topic||topic.task!==work.taskId)return;
  setTeamMode(true);setOpen(true);setQuestion(topic.text);
  requestAnimationFrame(()=>document.getElementById("team-dialog")?.scrollIntoView({block:"center"}));
 },[topic,work.taskId]);
 const offset=teamMode?nextTurn(rows,teamRoles,question):0;
 const tail=rows.slice(-teamRoles.length),last=tail.at(-1);
 const completeRound=teamRoles.length>0&&tail.length===teamRoles.length&&!!last&&tail.every((r,i)=>r.role===teamRoles[i]&&r.state==="COMPLETE"&&r.question===last.question&&r.artifactSha256===last.artifactSha256&&r.evidence.mode==="TEAM_DISCUSSION");
 const apply=async()=>{
  if(!completeRound||!last||loading||busy||!window.confirm("Передать итог обсуждения ответственному двойнику для новой редакции артефакта? Текущее задание будет возвращено на доработку."))return;
  setLoading(true);onBusy(true);setError("");
  try{onApplied(await R.applyDiscussion(connection,runId,work.taskId,work.inputSha256,last.id));}catch(e){setError(errorText(e));}finally{setLoading(false);onBusy(false);}
 };
 const refresh=async()=>{setLoading(true);setError("");try{setRows(await R.consultations(connection,runId,work.taskId,work.inputSha256));}catch(e){setError(errorText(e));}finally{setLoading(false);}};
 useEffect(()=>{if(open)void refresh();},[open,runId,work.taskId,work.inputSha256]);
 const send=async(rework=false)=>{
  if(loading||busy||!question.trim())return;
  const targets=teamMode?teamRoles.slice(offset):[role];
  if(rows.length+targets.length>12)return;
  setLoading(true);onBusy(true);setError("");
  try{
   let ownerAnswer="";
   for(const target of targets){
    const row=await R.consult(connection,runId,work.taskId,work.inputSha256,crypto.randomUUID(),question.trim(),target,teamMode);
    ownerAnswer=row.id;
    setRows(old=>[...old.filter(r=>r.id!==row.id),row]);
    if(row.state!=="COMPLETE"){setError("Ответ "+(roles[target]??target)+" не подтверждён: "+diagnostic(row.evidence.failureCode??row.state)+". Обсуждение остановлено. Автоматического повтора нет.");return;}
   }
   if(rework&&teamMode&&ownerAnswer){
    onApplied(await R.applyDiscussion(connection,runId,work.taskId,work.inputSha256,ownerAnswer));
   }
   setQuestion("");
  }catch(e){
   setError(errorText(e)+" Текст вопроса сохранён в форме.");
   try{setRows(await R.consultations(connection,runId,work.taskId,work.inputSha256));}
   catch{setError(errorText(e)+" Не удалось сверить историю. Обновите её перед повтором.");}
  }
  finally{setLoading(false);onBusy(false);}
 };
 return <section id="team-dialog" className="artifact-document twin-consultation">
  <div className="panel-heading"><div><span className="eyebrow">Консультация</span><h3>{teamMode?"Обсуждение команды":"Консультация с двойником"}</h3><p className="muted tiny">{ownAvailable?roles[role]??role:"Команда специалистов"} · та же редакция артефакта и закреплённые знания</p></div><button type="button" aria-expanded={open} onClick={()=>setOpen(x=>!x)}>{open?"Свернуть":"Открыть диалог"}</button></div>
  {open&&<>
   <p className="muted tiny">История сохраняется в задании. Для изменения документа выберите доработку.</p>
   <Conversation rows={rows} teamRoles={teamRoles}/>
   {error&&<p className="notice error" role="alert">{error}</p>}
   <div className="actions">{ownAvailable&&<button type="button" aria-pressed={!teamMode} disabled={loading} onClick={()=>setTeamMode(false)}>Свой двойник</button>}<button type="button" aria-pressed={teamMode} disabled={loading} onClick={()=>setTeamMode(true)}>Обсуждение команды</button></div>
   {teamMode&&<p className="muted tiny">{teamRoles.map(r=>roles[r]??r).join(" → ")}. Последний участник — ответственный владелец, получает ответы остальных и формирует итог.</p>}
   <label>Вопрос по артефакту<textarea rows={3} maxLength={6000} disabled={loading||busy} value={question} onChange={e=>setQuestion(e.target.value)} placeholder="Например: какие ограничения необходимо уточнить в REQ_...?" /></label>
   {completeRound&&<div className="review-delta"><strong>Итог обсуждения сформирован владельцем</strong><p>Передать его в реальную доработку, затем автоматически проверить новую редакцию и определить согласующих.</p><button type="button" className="primary" disabled={loading||busy} onClick={()=>void apply()}>Учесть обсуждение и отправить на доработку</button></div>}
   {teamMode&&<p className="muted tiny">При выборе доработки итог автоматически получит владелец. Согласовать новую редакцию можно будет после проверки.</p>}
   <div className="actions">{teamMode&&<button className="primary" disabled={loading||busy||!question.trim()||rows.length+teamRoles.length-offset>12} onClick={()=>void send(true)}>Обсудить и доработать документ</button>}
   <button disabled={loading||busy||!question.trim()||rows.length+(teamMode?teamRoles.length-offset:1)>12} onClick={()=>void send()}>{loading?"Получаем ответ…":teamMode?offset?"Продолжить обсуждение":"Только обсудить":"Отправить вопрос"}</button><button disabled={loading} onClick={()=>void refresh()}>Обновить историю</button><small>{rows.length}/12 модельных ответов в задании</small></div>
  </>}
 </section>;
}


/** Read actual completed work and receipts. Never generate a fictional discussion. */
export function AgentExchange({work,onFocus}:{work:R.Work[];onFocus:(id:string)=>void}){
 const rows=work.filter(w=>w.state==="COMPLETE"&&["agent.review","agent.integrate","review.plan","collective.review","collective.integrate","collective.plan"].includes(w.operation));
 if(!rows.length)return null;
 const rounds=reviewRounds(work);
 const last=rounds[0];
 return <>
 {last&&<section className="artifact-document">
  <strong>{artifactNames[last.type]??last.type} · последний завершённый раунд проверки · {last.round}</strong>
  <p>{last.integrate?"Передано автору на правку":"Передано на согласование"} · новых заключений модели — {last.fresh} · использовано повторно — {last.reused}</p>
  {last.reason&&<p>{last.reason}</p>}
  <details><summary>Все завершённые раунды ({rounds.length})</summary>
   {rounds.map(r=><p key={r.id}><button type="button" onClick={()=>onFocus(r.id)}>{artifactNames[r.type]??r.type} · раунд {r.round}</button>
    {" "} · новых заключений — {r.fresh} · повторных — {r.reused} · замечаний — {r.issues} · {r.integrate?"правка":"согласование"}</p>)}
  </details>
 </section>}
 <details className="artifact-document agent-exchange"><summary><strong>Взаимодействие цифровых двойников ({rows.length} операций)</strong></summary>
  <p className="muted tiny">Фактические заключения, решение о доработке и передача замечаний. Исторические независимые заключения не являются диалогом.</p>
  {rows.map(w=>{const m=w.result._sdd as Record<string,unknown>|undefined;const role=String(m?.role??"");
    const refs=Array.isArray(m?.peerReviewTaskIds)?m.peerReviewTaskIds:Array.isArray(m?.reviewTaskIds)?m.reviewTaskIds:Array.isArray(m?.receivedOpinionTaskIds)?m.receivedOpinionTaskIds:[];
    return <article className="agent-exchange-row" key={w.taskId}><strong>{["agent.review","collective.review"].includes(w.operation)?roles[role]??role:["agent.integrate","collective.integrate"].includes(w.operation)?(roles[role]??role)+" · итоговая редакция":"Оркестратор · решение по заключениям"}</strong>
    {["agent.review","collective.review"].includes(w.operation)&&<><small>{m?.unaffectedChanges?"Локальная правка другой задачи · без вызова модели":m?.reusedOpinionTaskId?"Повторно использовано ранее полученное заключение":"Получено заключение модели"}</small><StoredOpinion work={w}/></>}
    {typeof m?.routingReason==="string"&&<p>{m.routingReason}</p>}
    {["review.plan","collective.plan"].includes(w.operation)&&<p>{w.result.reviewAction==="INTEGRATE"?"Передать замечания владельцу":"Завершить раунд проверки"} · замечаний в раунде — {Array.isArray(m?.issues)?m.issues.length:String(m?.actionable??"—")}</p>}
    {["agent.integrate","collective.integrate"].includes(w.operation)&&<p>Владелец получил замечания коллег и вернул редакцию. {(m?.inference as Record<string,unknown>|undefined)?.changedTargets instanceof Array?"Изменены: "+((m?.inference as Record<string,unknown>).changedTargets as string[]).join(", "):""}</p>}
    {refs.length>0&&<div className="actions">{refs.filter(x=>typeof x==="string").map((id,i)=><button type="button" key={id} onClick={()=>onFocus(id)}>Входное сообщение / результат {i+1}</button>)}</div>}
    </article>;
  })}
 </details></>;
}



const resolutionLabels:Record<string,string>={APPLIED:"Правка внесена",REJECTED:"Возражение владельца",OPEN:"Открытый вопрос"};
export function CollectiveResults({replies=[],work,raw,type,policy,disabled,onReturn,destinations={},onHandoff,onDiscuss,revision}:{
 replies?:R.Reply[];work:R.Work[];raw:string;type:string;policy:string;disabled:boolean;destinations?:Record<string,string>;onHandoff?:(feedback:string)=>Promise<void>;onReturn?:(feedback:string)=>Promise<void>;onDiscuss?:(q:string)=>void;revision?:number
}){
 const {groups,technical,ready,producer,reason,planId}=decisionModel(work,raw,type,policy);
 const [answers,setAnswers]=useState<Record<string,string>>({});
 const doc=parseArtifact(raw),owner=roles[policy.split(";")[0]]??policy.split(";")[0];
 const latest=work.find(w=>w.taskId===producer&&w.operation==="collective.integrate"&&w.result.artifact===raw);
 const meta=latest?.result._sdd as {issues?:Issue[];inference?:{resolutions?:Resolution[]}}|undefined;
 const resolutions=meta?.inference?.resolutions??[];
 const applied=resolutions.filter(a=>a.status==="APPLIED").length;
 const feedback=decisionFeedback(groups,answers);
 const [sending,setSending]=useState(false),[sendError,setSendError]=useState("");
 async function send(){
  if(!onReturn||disabled||sending||!feedback||feedback.length>23000)return;
  setSending(true);setSendError("");
  try{await onReturn(feedback);}
  catch(e){setSendError(errorText(e)+(e instanceof ApiFailure?" ("+e.code+")":""));}
  finally{setSending(false);}
 }
 const [routes,setRoutes]=useState<Record<string,string>>({});
 const [reasons,setReasons]=useState<Record<string,string>>({});
 const ref=(i:Issue)=>JSON.stringify([planId,i.sourceTaskId,i.id]);
 const [split,setSplit]=useState(false);
 const combined=technicalGroups(technical);
 const shown=split?technical.map(i=>[i]):combined;
 const required=groups.flatMap(g=>g.items);
 const selected=[...required,...technical].filter(i=>routes[ref(i)]);
 const visible=[...required,...shown.map(g=>g[0])].filter(i=>routes[ref(i)]);
 const unresolved=required.filter(i=>!routes[ref(i)]).length;
 const batch=selected.map(i=>{
  const key=ref(i),stage=routes[key];
  return {sourceTaskId:i.sourceTaskId,issueId:i.id,...(stage==="CLOSE"?{stage:"",reason:reasons[key]?.trim()??""}:{stage})};
 });
 const message="SDD-HANDOFF-1 "+JSON.stringify({plan:planId,routes:batch});
 const valid=batch.length>0&&!unresolved&&message.length<=23000&&batch.every(r=>r.stage?!!destinations[r.stage]:"reason" in r&&!!r.reason);
 function disposition(items:Issue[]){
  if(!onHandoff||!planId)return null;
  const key=ref(items[0]),stage=routes[key]??"";
  const update=(v:string)=>setRoutes(old=>({...old,...Object.fromEntries(items.map(i=>[ref(i),v]))}));
  const suggested=doc?.nodes.find(n=>n.id===items[0].target)?.artifactType;
  return <div className="handoff-choice">
   <label>Итоговое решение по замечанию
    <select value={stage} disabled={disabled||sending} onChange={e=>update(e.target.value)}>
     <option value="">Не выбрано</option>
     <option value="CLOSE">Закрыть с обоснованием</option>
     {Object.entries(destinations).map(([id,role])=><option key={id} value={id}>Передать · {artifactNames[id]??id} · {roleNames[role]??role}{id===suggested?" (по задаче)":""}</option>)}
    </select>
   </label>
   {stage==="CLOSE"&&<label>Почему текущая редакция приемлема
    <textarea rows={2} maxLength={1000} disabled={disabled||sending} value={reasons[key]??""}
      onChange={e=>setReasons(old=>({...old,...Object.fromEntries(items.map(i=>[ref(i),e.target.value]))}))}/>
   </label>}
  </div>;
 }
 async function transfer(){
  if(!valid||!planId||!onHandoff||sending||disabled)return;
  const summary=visible.map(i=>i.target+" → "+(artifactNames[routes[ref(i)]]??"закрыть с обоснованием")).join("\n");
  if(!window.confirm("Согласовать текущую редакцию без изменения текста? Ваше задание завершится. Остальные обязательные согласования сохранятся.\n"+summary))return;
  setSending(true);setSendError("");
  try{await onHandoff(message);}
  catch(e){setSendError(errorText(e)+(e instanceof ApiFailure?" ("+e.code+")":""));}
  finally{setSending(false);}
 }
 const remaining=groups.filter(g=>!answers[g.key]?.trim()).length;
 const choose=(key:string,value:string)=>setAnswers(old=>({...old,[key]:value}));
 if(!ready)return null;
 return <section className="artifact-document collective-results">
  <span className="eyebrow">Итог работы команды · {owner}</span>
  <h2>{doc?.title}{revision?" · Редакция "+revision:""}</h2>
  <div className="progress-line"><span>✓ Обсуждение завершено</span>
   {applied>0&&<span>Замечаний с внесёнными правками — {applied}</span>}
   {groups.length?<span className="pending-count">Требуют решения — {groups.length}</span>:<span>Открытых вопросов к вам нет</span>}
  </div>
  {reason&&<p>{reason}</p>}
  {groups.map(({key,target,items},index)=>{
   const title=doc?.nodes.find(n=>n.id===target)?.title??(target==="DOCUMENT"?"Документ целиком":target);
   const proposals=consolidate(items,meta?.issues??[],resolutions,policy.split(";")[0]);
   const options=proposals.map(p=>p.text);
   const answer=answers[key];
   const previous=priorAnswer(replies,type,target,items[0]?.topic);
   const reuse=previous?.answer;
   const sources=proposals.flatMap(p=>p.sources);
   const observations=[...new Set(items.map(i=>i.observation))];
   return <article className="decision-card" key={key}>
    <small>Вопрос {index+1} из {groups.length} · <Names ids={[target]}/></small><h3>{title}</h3>
    {previous&&<aside><strong>Вы уже отвечали по этой теме · {previous.actor}</strong>
     <small>Задание {previous.taskId} · это не согласование документа</small>
     <p style={{whiteSpace:"pre-wrap"}}>{previous.answer}</p>
     {onReturn&&reuse&&reuse.length<=6000&&<button type="button" disabled={disabled||!!answer} onClick={()=>choose(key,reuse)}>Подставить ответ для проверки</button>}
    </aside>}
    <Readable content={observations[0]}/>
    {items.some(item=>item.severity==="BLOCKER")&&<strong className="pending-count">Есть препятствие для приёмки</strong>}
    {proposals.length>1&&<p className="muted">Различающихся предложений — {proposals.length}. Выберите одно или сформулируйте своё решение.</p>}
    {proposals.map(({text,points,sources:authors},i)=>{const diff=difference(options,i);return <div className="choice" key={text}>
     <div className="proposal">
      <strong>{proposals.length===1?"Предложение команды":"Вариант "+(i+1)}</strong>
      {points.length?<ol>{points.map(point=><li key={point}><Readable content={point}/></li>)}</ol>:proposals.length===1?<Readable content={text}/>:<p>{diff.start} {diff.change&&<mark>{diff.change}</mark>} {diff.end}</p>}
      <small>Авторы формулировок — {[...new Set(authors.map(a=>roles[a.role]??a.role))].join(", ")}</small>
     </div>
     {onReturn&&<button type="button" disabled={disabled} aria-pressed={answer===text} onClick={()=>choose(key,text)}>{answer===text?"Выбрано":proposals.length===1?"Принять предложение":"Выбрать вариант "+(i+1)}</button>}
    </div>})}
    <details className="decision-sources"><summary>Исходные формулировки ({sources.length}) и замечания</summary>
     {sources.map(({role,text,issue,owner},i)=><article key={i}>
      <strong>{roles[role]??role} · {issue.id}</strong>
      {!owner&&<p>{issue.observation}</p>}<p>{text}</p>
     </article>)}
    </details>
    {new Set(items.map(i=>i.recommendation)).size===1?disposition(items):onHandoff&&items.map(i=><div key={ref(i)}><p>{i.recommendation}</p>{disposition([i])}</div>)}
    {onReturn&&<><div className="actions">
     <button type="button" disabled={disabled} onClick={()=>choose(key,answer&&!options.includes(answer)?answer:"")}>Указать своё решение</button>
     {onDiscuss&&<button type="button" disabled={disabled} onClick={()=>onDiscuss([target,items[0].observation,...(answer?[answer]:options)].join("\n").slice(0,1500))}>Обсудить с командой</button>}
    </div>
    {answer!==undefined&&!options.includes(answer)&&<label>Ваше решение<textarea rows={3} disabled={disabled} maxLength={6000} value={answer} onChange={e=>choose(key,e.target.value)}/></label>}</>}
   </article>;
  })}
  {technical.length>0&&<details><summary>Технические замечания команды ({shown.length})</summary>
   <p>Остались после последней проверки. При возврате владелец получит их вместе с вашими решениями.</p>
   {combined.length<technical.length&&<label><input type="checkbox" checked={split} disabled={sending||technical.some(i=>routes[ref(i)])}
     onChange={e=>setSplit(e.target.checked)}/> Принимать решения отдельно по каждому отзыву</label>}
   {shown.map(items=>{
    const i=items[0];
    const title=doc?.nodes.find(n=>n.id===i.target)?.title??(i.target==="DOCUMENT"?"Документ целиком":i.target);
    return <article key={ref(i)}><strong>{title} · {severities[i.severity]}</strong>
     <Readable content={i.observation}/><Readable content={i.recommendation}/>
     {items.length>1&&<details><summary>Общее предложение · все отзывы ({items.length}) · {[...new Set(items.map(x=>roleNames[x.from]??x.from))].join(", ")}</summary>
      {items.map(x=><div key={ref(x)}><strong>{roleNames[x.from]??x.from}</strong><Readable content={x.observation}/></div>)}
     </details>}
     {disposition(items)}</article>;
   })}
  </details>}
  {resolutions.length>0&&<details><summary>Как владелец обработал замечания ({resolutions.length})</summary>
   {resolutions.map(a=><article key={a.id}><p>{meta?.issues?.find(i=>i.id===a.id)?.observation}</p><strong>{resolutionLabels[a.status]}</strong><p>{a.rationale}</p></article>)}
  </details>}
  {onReturn&&(groups.length>0||technical.length>0)&&<>
   {selected.length>0?<aside className="handoff-confirm">
    <strong>Итоговое согласование без изменения документа</strong>
    <p>Передать на следующие этапы — {visible.filter(i=>routes[ref(i)]!=="CLOSE").length}. Закрыть — {visible.filter(i=>routes[ref(i)]==="CLOSE").length}. Передача произойдёт после принятия документа.</p>
    {unresolved>0&&<p>Осталось принять решений — {unresolved}.</p>}
    {message.length>23000&&<p>Сократите обоснования.</p>}
    {Object.values(answers).some(v=>v.trim())&&<p>Текст для доработки не входит в итоговое согласование. <button type="button" onClick={()=>setAnswers({})}>Очистить ответы для доработки</button></p>}
    <button className="primary" type="button" disabled={disabled||sending||!valid||Object.values(answers).some(v=>v.trim())} onClick={()=>void transfer()}>Согласовать и зафиксировать решения</button>
    <button type="button" disabled={sending} onClick={()=>setRoutes({})}>Отменить выбор</button>
   </aside>:<p aria-live="polite">{remaining?"Выберите итоговые решения выше или подготовьте ответы для доработки. Осталось ответов — "+remaining:feedback.length>23000?"Сократите ответы на "+(feedback.length-23000)+" символов.":"Доработка создаст новую редакцию и запустит её проверку."}</p>}
   {sendError&&<div role="alert" className="notice error"><strong>Передача решений не подтверждена</strong>
    <p>{sendError}</p><p>Ответы остались в форме. Перед обновлением страницы скопируйте их.</p>
    <details><summary>Текст для копирования</summary><textarea readOnly rows={8} onFocus={e=>e.target.select()}
      value={groups.map(g=>answers[g.key]).join("\n\n")}/></details></div>}
   <button type="button" className="primary" disabled={selected.length>0||disabled||sending||!feedback||feedback.length>23000} onClick={()=>void send()}>
    {sending?"Передаём решения…":groups.length?"Отправить на доработку и повторную проверку":"Передать технические замечания на доработку"} · {owner}
   </button>
  </>}
 </section>;
}

export function StageDecisions({work,destination}:{work:R.Work[];destination?:string}){
 const producers=new Map<string,R.Work>(),accepted=new Set<string>();
 const records:{owner:R.Work;source:string;entry:Record<string,string>}[]=[];
 for(const w of work){
  if(w.state!=="COMPLETE")continue;
  const meta=w.result._sdd as Record<string,unknown>|undefined;
  const source=meta?.artifactType;
  if(typeof source!=="string")continue;
  if(w.operation==="artifact.accept"){
   const prior=producers.get(source);
   if(prior&&typeof w.result.artifactRevision==="string"&&prior.result.artifact===w.result.artifactRevision)accepted.add(prior.taskId);
  }
  if(["agent.execute","agent.rework","agent.integrate","collective.integrate","human.produce","human.rework","human.review"].includes(w.operation))producers.set(source,w);
  if(w.operation!=="human.review"||w.result.decision!=="APPROVE"||w.inputs.artifact!==w.result.artifact)continue;
  for(const entry of Array.isArray(meta?.stageHandoffs)?meta.stageHandoffs:[meta?.stageHandoff]){
   if(entry&&typeof entry.stage==="string"&&typeof entry.question==="string")records.push({owner:w,source,entry});
  }
 }
 const current=(row:typeof records[number])=>producers.get(row.source)?.taskId===row.owner.taskId;
 const visible=destination?records.filter(r=>r.entry.stage===destination&&current(r)&&accepted.has(r.owner.taskId)):records;
 if(!visible.length)return null;
 return <details><summary>{destination?"Замечания с предыдущих этапов":"Итоговые решения по замечаниям"} ({visible.length})</summary>
  {visible.map(({source,entry:h,owner},i)=><article key={owner.taskId+"-"+i}>
   <strong>{artifactNames[source]??source} → {h.stage?(artifactNames[h.stage]??h.stage)+" · "+(roleNames[h.role]??h.role):"Закрыто с обоснованием"}</strong>
   <p>{h.question}</p><p>{h.stage?h.instruction:h.reason}</p>
   <small>{owner.actor} · {h.task} · {!current(visible[i])?"Предыдущая редакция":accepted.has(owner.taskId)?"Редакция принята":"Ожидает принятия редакции"}</small>
  </article>)}
 </details>;
}
