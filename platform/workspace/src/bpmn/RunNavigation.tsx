import type {Detail,Work,RouteStep} from "./runtime-api";
import {artifactNames,roles,actorLabel,workLabel,opLabel,successors} from "./RuntimeRoute";
import {workStatus} from "./runtime-work";
import "./run-navigation.css";

const sections={work:"Сейчас",map:"Карта проекта",graph:"Знания продукта",documents:"Документы",history:"История",passport:"Паспорт проекта",memory:"Общая память",decisions:"Решения",usage:"Расход токенов",tech:"Технические данные"};
export type Section=keyof typeof sections;
export function RunNavigation({detail,section,go}:{detail:Detail;section:Section;go:(v:Section)=>void}){
 const count=new Set(detail.artifacts?.map(a=>a.revision.type)).size;
 const available:Section[]=["work","map","documents","history"];
 if(detail.project?.snapshot?.projectId)available.splice(2,0,"graph");
 if(detail.project||detail.passport)available.push("passport");
 if(detail.passport)available.push("memory","decisions","usage");
 return <nav className="run-nav" aria-label="Разделы задачи">
  {available.map(key=><button type="button" key={key} aria-current={section===key?"page":undefined} onClick={()=>go(key)}>
   {sections[key]}{key==="documents"&&count>0&&<span>{count}</span>}
  </button>)}
  <button type="button" className="run-tech" aria-pressed={section==="tech"} onClick={()=>go("tech")}>
   <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true"><path d="m7 6-6 6 6 6m10-12 6 6-6 6M14 3l-4 18"/></svg>
   {section==="tech"?"Скрыть технические данные":sections.tech}
  </button>
 </nav>;
}
function performer(step:RouteStep|undefined,w:Work){
 const role=roles[step?.role??""];
 if(w.kind==="HUMAN")return role??"Исполнитель";
 if(w.kind==="AGENT"&&role)return "Цифровой специалист · "+role;
 return actorLabel(step,w);
}
export function WorkHeading({detail,w,step,actor,editable,revision}:{detail:Detail;w:Work;step?:RouteStep;actor?:string;editable:boolean;revision?:number}){
 const status=workStatus(w,actor,detail.automaticDispatch,editable);
 const next=successors(detail.route,w.activityId);
 const stage=artifactNames[step?.artifactType??""];
 const label=opLabel(w.operation);
 const title=stage&&label!==w.operation?label:workLabel(step,w);
 return <header className={"task-focus "+status.tone}>
  <div className="task-top"><span className="eyebrow">{stage??"Текущий шаг"}{revision?" · Редакция "+revision:""}</span>
   <strong className="task-status" role="status">{status.text}</strong></div>
  <h2>{title}</h2>
  <div className="task-meta"><span>{performer(step,w)}{w.kind==="HUMAN"&&actor===w.assignee?" · вы":""}</span>
   {next.length===1&&!next[0].condition&&next[0].step.operation&&<span>Далее · {opLabel(next[0].step.operation)}</span>}
   {next.length>1&&w.kind==="HUMAN"&&<span>Следующий шаг зависит от решения</span>}
  </div>
 </header>;
}
export function RunHistory({detail,rows,selected,onSelect}:{detail:Detail;rows:Work[];selected?:string;onSelect:(id:string)=>void}){
 const steps=new Map(detail.route?.steps.map(s=>[s.id,s]));
 return <div className="history-list">
  <h2>Завершённые задания · {rows.length}</h2>
  {!rows.length&&<p>Пока нет завершённых заданий.</p>}
  {rows.slice().reverse().map(w=>{
   const step=steps.get(w.activityId);
   return <button key={w.taskId} aria-pressed={selected===w.taskId} onClick={()=>onSelect(w.taskId)}>
    <span>{artifactNames[step?.artifactType??""]??"Процесс"}</span>
    <strong>{workLabel(step,w)}</strong><span>{performer(step,w)} →</span>
   </button>;
  })}
 </div>;
}
