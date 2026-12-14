import type {Work} from "./runtime-api";
import {recoveryState,validationProblem} from "./service-recovery";

type Action="READ"|"VALIDATE"|"CARDS";
export function ServiceRecovery({w,editable,busy,run}:{w:Work;editable:boolean;busy:boolean;run:(action:Action)=>void}){
 const {validation,cards,canValidate,canResume,linked,events}=recoveryState(w);
 const publish=["kaneo.task.publish","kaneo.task.completePr"].includes(w.operation);
 return <section className="notice">
  {validation?<><strong>Редакция сохранена. Агенту не нужно готовить её заново.</strong>
    <p role="alert">{validationProblem(w.failureCode??"")}</p>
    <p>Сверка читает готовый отчёт. Повтор проверяет ту же редакцию в Sandbox. После подтверждения результата процесс продолжится по схеме BPMN.</p>
   </>:cards?<><strong>Создание карточек приостановлено</strong>
    <p>Подтверждённых связей в журнале — {linked}. Сверка не меняет доску. При продолжении оркестратор проверит существующие карточки и создаст только те, которые ещё не пытался создать.</p>
    {w.failureCode==="bpmn-kaneo-link-unknown"&&<p>Проверьте связь карточки с историей в Kaneo. Результат записи неизвестен, повторная запись заблокирована.</p>}
    </>:<p>Операция остановлена. Сначала проверьте фактический результат.</p>}
  {editable?<div className="actions">
    <button disabled={busy} onClick={()=>run("READ")}>{validation?"Сверить квитанцию":publish?"Сверить Kaneo и завершить публикацию в GitHub":"Сверить фактический результат (без записи)"}</button>
    {canValidate&&<button disabled={busy} onClick={()=>{if(window.confirm("Проверить сохранённую редакцию без вызова агентов? Последующие шаги BPMN могут вызвать агентов."))run("VALIDATE");}}>Повторить валидацию без агентов</button>}
    {canResume&&<button disabled={busy} onClick={()=>{if(window.confirm("Продолжить создание недостающих карточек и связей в Kaneo?"))run("CARDS");}}>Продолжить создание карточек</button>}
  </div>:<p>Восстановление доступно оператору.</p>}
  <details><summary>Диагностика операции</summary><code>{w.failureCode}</code>
   {events.map((e,i)=><div key={i}><small>{e.at} · {e.phase} · {e.reference} · {e.operation}</small></div>)}
  </details>
 </section>;
}
