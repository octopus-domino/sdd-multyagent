import type {Detail} from "./runtime-api";
import {artifactNames,roles} from "./RuntimeRoute";
import {Readable} from "./GraphReader";

export function DecisionHistory({detail}:{detail:Detail}){
 const replies=detail.passport?.replies??[];
 const approvals=detail.work.filter(w=>w.state==="COMPLETE"&&["human.review","human.decide"].includes(w.operation));
 return <section className="panel">
  <h3>Ответы людей · {replies.length}</h3>
  <p>Ответ уточняет содержание работы. Для утверждения редакции нужно отдельное согласование.</p>
  {replies.slice().reverse().map(r=><article className="requirement-card" key={r.taskId}>
   <strong>{artifactNames[r.type]??r.type} · {roles[r.role]??r.role}</strong>
   {r.decisions?.length?r.decisions.map((d,i)=><div key={i}><h4>{d.topic}</h4><Readable content={d.answer}/></div>):<Readable content={r.answer}/>}
  </article>)}
  <h3>История согласований и возвратов</h3>
  {approvals.slice().reverse().map(w=>{
   const type=(w.result._sdd as {artifactType?:string})?.artifactType??"";
   const status=w.result.decision;
   return <p key={w.taskId}><b>{artifactNames[type]??type}</b> · {w.actor} · {status==="APPROVE"?"Согласовано":status==="REWORK"?"На доработку":status==="REJECT"?"Отклонено":"Рассмотрено"}</p>;
  })}
 </section>;
}
