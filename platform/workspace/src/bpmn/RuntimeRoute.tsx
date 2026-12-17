import {stageProgress,productProgress} from "./runtime-work";
import type {Detail,Route,RouteStep,Work} from "./runtime-api";
import {parseHumanEditRef,parseArtifact,documentDiff} from "./artifact-document";

export const roles:Record<string,string>={analyst:"Аналитик",lead:"ИТ-лид",architect:"Архитектор",developer:"Разработчик",peer:"Независимый разработчик",qa:"QA",sdet:"Автотестировщик",devops:"DevOps",operations:"Сопровождение",product:"Владелец продукта",security:"Безопасность"};
export const artifactNames:Record<string,string>={requirements:"Требования / ТЗ","implementation-plan":"Декомпозиция",architecture:"Архитектурное решение","architecture-model":"Архитектурная модель",api:"API-контракт","test-plan":"Тест-план","contract-tests":"Контрактные проверки",code:"Разработка","automated-tests":"Автотесты","quality-review":"Проверка качества","developer-review":"Ревью кода","architecture-review":"Архитектурное ревью","pr-review":"Техническое ревью PR",deployment:"Подготовка поставки",runbook:"Сопровождение / Runbook","release-review":"Готовность к выпуску"};
const ops:Record<string,string>={"stage.register":"Регистрация итогового решения","stage.receive":"Получение замечаний предыдущих этапов","kaneo.story.read":"Прочитать User Story","knowledge.pin":"Подобрать и закрепить знания","kaneo.task.create":"Создать задачу в Kaneo","kaneo.task.createMany":"Создать задачи по декомпозиции","kaneo.task.pick":"Определить работы этапа","kaneo.task.assign":"Назначить исполнителя","kaneo.task.publish":"Опубликовать результат этапа","kaneo.task.rework":"Вернуть работы на доработку","agent.execute":"Подготовить артефакт","agent.review":"Независимое заключение","agent.integrate":"Учесть замечания коллег","collective.review":"Коллективное ревью","collective.integrate":"Сформировать итоговую редакцию","collective.plan":"Оценить раунд обсуждения","review.plan":"Определить необходимость доработки","agent.rework":"Исправить артефакт","human.produce":"Подготовить артефакт вручную","human.rework":"Исправить вручную","human.review":"Проверить и отредактировать","human.decide":"Принять решение","human.work":"Проверить прочитанный текст","artifact.validate":"Проверить артефакт","approval.plan":"Определить необходимые согласования","artifact.accept":"Принять редакцию","sandbox.test":"Выполнить тесты в Sandbox","git.checkout":"Подготовить ветку","git.commit":"Создать коммит","git.pr.upsert":"Создать или обновить PR","git.pr.await":"Ожидать решения по PR","kaneo.task.completePr":"Завершить разработку по PR","product.ready":"Проверить готовность комплекта"};
export const opLabel=(operation:string)=>ops[operation]??operation;
export function stepLabel(step:RouteStep|undefined,operation:string){
 if(!step)return opLabel(operation);
 return step.name===step.operation||!step.name?opLabel(operation):step.name;
}
export function workLabel(step:RouteStep|undefined,w:Work){
 if(w.operation==="agent.rework"&&parseHumanEditRef(w.inputs.feedback))return "Применить точные человеческие правки";
 return stepLabel(step,w.operation);
}
export function actorLabel(step:RouteStep|undefined,w?:Work){
 const humanEdit=w?.operation==="agent.rework"?parseHumanEditRef(w.inputs.feedback):null;
 if(humanEdit)return "Runtime · правки "+(roles[humanEdit.role]??humanEdit.role)+" · без модели";
 const kind=step?.kind??w?.kind,role=step?.role??"",label=roles[role]??role;
 if(kind==="AGENT")return "Цифровой двойник"+(label?" · "+label:"");
 if(kind==="HUMAN")return "Человек"+(label?" · "+label:"")+" · "+(w?.assignee??step?.assignee??"");
 if(kind==="END")return "Завершение";
 return (step?.operation??w?.operation??"").startsWith("kaneo.")?"Адаптер Kaneo":(step?.operation??w?.operation??"").startsWith("git.")?"Адаптер GitHub":(step?.operation??w?.operation)==="sandbox.test"?"Sandbox":(step?.operation??w?.operation)==="artifact.validate"?"Валидатор":"Оркестратор";
}
export function successors(route:Route|undefined,id:string):{step:RouteStep;condition:string}[]{
 if(!route)return [];
 const nodes=new Map(route.steps.map(s=>[s.id,s])),out:typeof route.edges=[];
 const bySource=new Map<string,typeof out>();
 for(const e of route.edges){const list=bySource.get(e.from)??[];list.push(e);bySource.set(e.from,list);}
 const result:{step:RouteStep;condition:string}[]=[];
 const walk=(key:string,conditions:string[],seen:Set<string>)=>{
  if(seen.has(key)||seen.size>route.steps.length||result.length>=24)return;
  const node=nodes.get(key);if(!node)return;
  if(node.kind!=="TRANSIT"){const condition=conditions.join(" → ");if(!result.some(r=>r.step.id===key&&r.condition===condition))result.push({step:node,condition});return;}
  const path=new Set(seen);path.add(key);
  for(const e of bySource.get(key)??[])walk(e.to,e.condition?[...conditions,e.condition]:conditions,path);
 };
 for(const e of bySource.get(id)??[])walk(e.to,e.condition?[e.condition]:[],new Set());
 return result;
}
/** Explain the actual pending assignment, not a guessed policy decision. */
function reviewReason(detail:Detail,w:Work,step:RouteStep|undefined):string{
 if(w.kind!=="HUMAN"||!["human.review","human.decide"].includes(w.operation)||!step?.artifactType||typeof w.inputs.artifact!=="string")return "";
 const type=step.artifactType,material=w.inputs.artifact;
 const plan=detail.work.filter(row=>row.state==="COMPLETE"&&row.operation==="approval.plan"&&row.inputs.artifact===material&&
  (row.result._sdd as Record<string,unknown>|undefined)?.artifactType===type).at(-1);
 const meta=plan?.result._sdd as Record<string,unknown>|undefined;
 const data=meta?.approvalPlan as {roles?:{role:string;scope:string;state:string;pendingParts?:string[];retainedParts?:string[]}[];initiator?:string}|undefined;
 const assigned=data?.roles?.find(r=>r.role===step.role);
 if(!assigned)return "";
 const scope=assigned.scope==="ALL"?"весь документ":assigned.scope;
 const previous=detail.work.filter(row=>row.state==="COMPLETE"&&row.actor===w.assignee&&["human.review","human.decide"].includes(row.operation)&&row.result.decision==="APPROVE"&&
  (row.result._sdd as Record<string,unknown>|undefined)?.artifactType===type&&
  (row.result._sdd as Record<string,unknown>|undefined)?.role===step.role).at(-1);
 const old=previous?.operation==="human.review"?previous.result.artifact:previous?.inputs.artifact;
 const base=typeof old==="string"?parseArtifact(old):null,next=parseArtifact(material);
 if(base&&next&&base.stepId===next.stepId){
  const changes=documentDiff(base,next);
  if(changes.length)return "Изменений после вашего предыдущего согласования: "+changes.length+". Область ответственности: "+scope+". Откройте задание — можно проверить изменения, не перечитывая весь документ.";
  return "Содержание совпадает с ранее согласованным, но текущий план не подтвердил перенос решения. Область: "+scope+".";
 }
 if(assigned.state==="CHANGED")return "Изменилась ваша область ответственности: "+scope+". Требуют подтверждения: "+(assigned.pendingParts?.length??0)+"; сохранены: "+(assigned.retainedParts?.length??0)+".";
 if(data?.initiator===step.role)return "Вы инициировали возврат. Требуется решение по исправленной редакции.";
 return "Для этой редакции ещё нет подтверждённого решения вашей роли. Область: "+scope+".";
}
export function RuntimeRoute({detail,onFocus}:{detail:Detail;onFocus:(id:string)=>void}){
 const nodes=new Map(detail.route?.steps.map(s=>[s.id,s])??[]);
 const completed=detail.work.filter(w=>w.state==="COMPLETE");
 const current=detail.work.filter(w=>["PENDING","CLAIMED","UNKNOWN"].includes(w.state));
 const latest=completed.at(-1),blocked=current.some(w=>w.state==="UNKNOWN");
 return <section className="runtime-route panel" aria-label="Маршрут и текущая ответственность">
  <div className="panel-heading"><div><span className="eyebrow">Маршрут User Story</span><h2>{blocked?"Процесс заблокирован":current.length?"Текущая работа":detail.instance.state==="ENDED"?"Процесс завершён":"Состояние процесса"}</h2><p className="muted tiny">Фактические шаги из опубликованной модели. Возможные следующие шаги не являются уже выданными заданиями.</p></div><strong>{completed.length} завершено</strong></div>
  {latest&&<div className="route-last"><span>✓ Последний завершённый шаг</span><strong>{workLabel(nodes.get(latest.activityId),latest)}</strong><small>{actorLabel(nodes.get(latest.activityId),latest)}</small><button onClick={()=>onFocus(latest.taskId)}>Результат</button></div>}
  {current.map(w=>{const step=nodes.get(w.activityId),next=successors(detail.route,w.activityId);return <div key={w.taskId} className={"route-current "+(w.state==="UNKNOWN"?"blocked":"")}><span className="eyebrow">{artifactNames[step?.artifactType??""]??"Операция процесса"}</span><h3>{workLabel(step,w)}</h3><p><strong>{actorLabel(step,w)}</strong> · {w.state==="UNKNOWN"?"Требуется вмешательство":w.state==="CLAIMED"?"Выполняется":"Ожидает"}</p>{w.failureCode&&<p className="notice error">{w.failureCode}</p>}{reviewReason(detail,w,step)&&<p className="route-review-reason"><strong>Почему назначено:</strong> {reviewReason(detail,w,step)}</p>}<button onClick={()=>onFocus(w.taskId)}>Перейти к заданию ↓</button><div className="route-next"><h4>Следующий шаг{next.length===1?"":" / варианты"}</h4>{next.length?next.map(n=><div key={n.step.id+"|"+n.condition}><span>→ {stepLabel(n.step,n.step.operation)}</span><small>{actorLabel(n.step)}{n.condition?" · "+n.condition:""}</small></div>):<p className="muted tiny">Нет подтверждённого следующего шага.</p>}</div></div>;})}
  {!!detail.route?.steps.length&&<details><summary>Все задания опубликованного маршрута ({detail.route.steps.filter(s=>s.operation).length})</summary><p className="muted tiny">Каталог задач модели, не линейный прогноз. Ветвления зависят от результатов.</p><div className="table-scroll"><table><thead><tr><th>Задание</th><th>Исполнитель</th><th>Фактическое состояние</th><th>Далее по модели</th></tr></thead><tbody>{detail.route.steps.filter(s=>s.operation).map(s=>{const rows=detail.work.filter(w=>w.activityId===s.id),last=rows.at(-1);return <tr key={s.id}><td>{stepLabel(s,s.operation)}<small>{artifactNames[s.artifactType]??""}</small></td><td>{actorLabel(s,last)}</td><td>{last?<button onClick={()=>onFocus(last.taskId)}>{last.state==="COMPLETE"?"Завершено":last.state==="UNKNOWN"?"Заблокировано":last.state==="CLAIMED"?"Выполняется":"Ожидает"}</button>:"Не достигнуто"}</td><td>{successors(detail.route,s.id).map(n=><div key={n.step.id+"|"+n.condition}>{stepLabel(n.step,n.step.operation)}{n.condition&&<small> · {n.condition}</small>}</div>)}</td></tr>;})}</tbody></table></div></details>}
 </section>;
}
export function RunProgress({detail}:{detail:Detail}){
 const rows=stageProgress(detail);
 if(!rows.length)return null;
 const accepted=rows.filter(r=>r.state==="Принято").length;
 const active=rows.filter(r=>r.state==="В работе"||r.state==="Заблокировано");
 const product=rows.some(r=>r.type==="code")?productProgress(detail):undefined;
 return <section className="panel route-stage-list">
  {product&&<>
   <div className="product-steps" aria-label="Готовность продукта">
    {[product.code,product.tests].map(s=><div key={s.type} data-done={s.accepted}>
     <b>{s.type==="code"?"Код":"Автотесты"}</b>
     <span>{active.find(a=>a.type===s.type)?.state??s.state}{s.files.length>0&&" · файлов "+s.files.length}</span></div>)}
    <div data-done={product.checked}><b>Проверка в Sandbox</b><span>{product.verification}</span></div>
    <div data-done={product.release}><b>Готовность к выпуску</b><span>{product.release?"Подтверждена":"Не подтверждена"}</span></div>
   </div>
   {[product.code,product.tests].map(s=>s.files.length>0&&<details className="product-files" key={s.type}>
    <summary>{s.type==="code"?"Посмотреть код":"Посмотреть автотесты"} · редакция {s.version} · {s.state}</summary>
    {s.files.map(([path,body])=><details key={path}><summary>{path}</summary><pre><code>{body}</code></pre></details>)}
   </details>)}
  </>}
  <details>
  <summary>Все этапы · принято {accepted} из {rows.length}
   <progress aria-label="Принято этапов" max={rows.length} value={accepted}/>
   {active.map(({type,state})=><span key={type}>{state} · {artifactNames[type]??type}</span>)}
  </summary>
  <div className="route-stage-grid">{rows.map(({type,state,owner})=>
   <div key={type} className={"route-stage "+(state==="Заблокировано"?"blocked":state==="В работе"?"active":state==="Принято"?"accepted":"")}>
    <strong>{artifactNames[type]??type}</strong><small>{owner?actorLabel(owner):"По маршруту"}</small><span>{state}</span>
   </div>)}
  </div>
 </details></section>;
}
