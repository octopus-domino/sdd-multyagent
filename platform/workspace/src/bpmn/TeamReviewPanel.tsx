import {useEffect,useState} from "react";
import {errorText} from "../api";
import {SafeMarkdown} from "../Artifacts";
import type {AuthoringConnection} from "./authoring-api";
import * as R from "./runtime-api";

type Finding={target:string;severity:string;observation:string;recommendation:string};
type Opinion={role:string;summary:string;artifactSha256:string;findings:Finding[]};
const roles:Record<string,string>={architect:"Цифровой архитектор",qa:"Цифровой QA",analyst:"Цифровой аналитик"};
const severities:Record<string,string>={BLOCKER:"Критично",MAJOR:"Существенно",MINOR:"Уточнение",QUESTION:"Открытый вопрос"};
function readOpinion(w:R.Work):Opinion|null{
 if(w.operation!=="agent.review"||w.state!=="COMPLETE"||typeof w.result.opinion!=="string")return null;
 try{
  const o=JSON.parse(w.result.opinion);
  if(o.schemaVersion!=="sdd-peer-review-1"||!["architect","qa"].includes(o.role)||typeof o.summary!=="string"||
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
   <span className="eyebrow">Командное ревью</span><h2>Заключения по этой редакции ТЗ</h2>
   <p className="muted tiny">Независимые рекомендации. Не являются формальной проверкой или решением человека.</p>
   {own&&<OpinionCard opinion={own} own/>}
   {others.map(o=><OpinionCard key={o.role} opinion={o}/>)}
 </section>;
}
export function StoredOpinion({work}:{work:R.Work}){const o=readOpinion(work);return o?<OpinionCard opinion={o}/>:null;}
export function TwinConsultation({connection,runId,work,role,busy}:{connection:AuthoringConnection;runId:string;work:R.Work;role:string;busy:boolean}){
 const [open,setOpen]=useState(false),[rows,setRows]=useState<R.Consultation[]>([]),[question,setQuestion]=useState(""),[loading,setLoading]=useState(false),[error,setError]=useState("");
 const refresh=async()=>{setLoading(true);setError("");try{setRows(await R.consultations(connection,runId,work.taskId,work.inputSha256));}catch(e){setError(errorText(e));}finally{setLoading(false);}};
 useEffect(()=>{if(open)void refresh();},[open,runId,work.taskId,work.inputSha256]);
 const send=async()=>{
  if(loading||busy||!question.trim())return;
  setLoading(true);setError("");
  try{
   const row=await R.consult(connection,runId,work.taskId,work.inputSha256,crypto.randomUUID(),question.trim());
   setRows(old=>[...old.filter(r=>r.id!==row.id),row]);setQuestion("");
   if(row.state==="UNKNOWN")setError("Ответ не подтверждён: "+String(row.evidence.failureCode??"unknown")+". Автоматического повтора нет.");
  }catch(e){setError(errorText(e)+" Проверьте историю диалога перед повторным вопросом.");}
  finally{setLoading(false);}
 };
 return <section className="artifact-document twin-consultation">
  <div className="panel-heading"><div><span className="eyebrow">Консультация</span><h3>Обсудить с двойником</h3><p className="muted tiny">{roles[role]??role} · та же редакция ТЗ и закреплённые знания</p></div><button onClick={()=>setOpen(x=>!x)}>{open?"Свернуть":"Открыть диалог"}</button></div>
  {open&&<>
   <p className="muted tiny">Вопросы и ответы сохраняются в задании. Двойник не меняет документ и не принимает решения за вас.</p>
   <div className="consult-turns">{rows.map(row=><article key={row.id}><div className="consult-question"><strong>Ваш вопрос</strong><p>{row.question}</p></div><div className="consult-answer"><strong>{roles[row.role]??row.role}</strong>{row.state==="COMPLETE"?<SafeMarkdown content={row.answer}/>:<p>{row.state==="CLAIMED"?"Запрос начат, ответ ещё не подтверждён":"Ответ не подтверждён · "+String(row.evidence.failureCode??"unknown")}</p>}</div></article>)}</div>
   {error&&<p className="notice error" role="alert">{error}</p>}
   <label>Вопрос по ТЗ<textarea rows={3} maxLength={1500} disabled={loading||busy} value={question} onChange={e=>setQuestion(e.target.value)} placeholder="Например: какие ограничения необходимо уточнить в REQ_...?" /></label>
   <div className="actions"><button className="primary" disabled={loading||busy||!question.trim()||rows.length>=12} onClick={()=>void send()}>{loading?"Получаем ответ…":"Отправить вопрос"}</button><button disabled={loading} onClick={()=>void refresh()}>Обновить историю</button><small>{rows.length}/12 вопросов в этом задании</small></div>
  </>}
 </section>;
}
