import type {Work,Recovery,RecoveryAction} from "./runtime-api";
import {recoveryState,validationProblem} from "./service-recovery";

type Action=RecoveryAction;
export function ServiceRecovery({w,editable,busy,run,info}:{w:Work;info?:Recovery;editable:boolean;busy:boolean;run:(action:Action)=>void}){
 const {validation,cards,canValidate,canResume,linked,events}=recoveryState(w);
 const allowed=(action:Action,fallback=false)=>info?info.actions.includes(action):fallback;
 const publish=["kaneo.task.publish","kaneo.task.completePr"].includes(w.operation);
 return <section className="notice">
  {allowed("RESTORE")?<strong>Ответ сохранён. Можно завершить задание без нового вызова модели.</strong>
    :w.operation==="sandbox.test"?<p>{w.failureCode==="bpmn-validation-running"?"Sandbox ещё выполняет проверку. Сверьте результат позже.":"Будут проверены файлы той же редакции Git. Повтор не меняет код."}</p>
    :validation?<><strong>Редакция сохранена. Агенту не нужно готовить её заново.</strong>
    <p role="alert">{validationProblem(w.failureCode??"")}</p>
    <p>Сверка читает готовый отчёт. Повтор проверяет ту же редакцию в Sandbox. После подтверждения результата процесс продолжится по схеме BPMN.</p>
   </>:cards?<><strong>Создание карточек приостановлено</strong>
    <p>Подтверждённых связей в журнале — {linked}. Сверка не меняет доску. При продолжении оркестратор проверит существующие карточки и создаст только те, которые ещё не пытался создать.</p>
    {w.failureCode==="bpmn-kaneo-link-unknown"&&<p>Проверьте связь карточки с историей в Kaneo. Результат записи неизвестен, повторная запись заблокирована.</p>}
    </>:<p>Операция остановлена. Сначала проверьте фактический результат.</p>}
  {editable?<div className="actions">
    {allowed("READ",true)&&<button disabled={busy} onClick={()=>run("READ")}>{validation?"Сверить квитанцию":publish?"Сверить Kaneo и завершить публикацию в GitHub":"Сверить фактический результат (без записи)"}</button>}
    {allowed("RESTORE")&&<button disabled={busy} onClick={()=>run("RESTORE")}>Завершить по сохранённому ответу</button>}
    {allowed("TEST")&&<button disabled={busy} onClick={()=>{if(window.confirm("Повторить проверку того же коммита в Sandbox?"))run("TEST");}}>Повторить тесты без агентов</button>}
    {allowed("RESUME")&&<button disabled={busy} onClick={()=>{if(window.confirm("Продолжить текущую операцию? Возможна запись в "+(publish?"Kaneo и GitHub":info?.component)+"."))run("RESUME");}}>Продолжить операцию · {info?.component}</button>}
    {allowed("VALIDATE",canValidate)&&<button disabled={busy} onClick={()=>{if(window.confirm("Проверить сохранённую редакцию без вызова агентов? Последующие шаги BPMN могут вызвать агентов."))run("VALIDATE");}}>Повторить валидацию без агентов</button>}
    {allowed("CARDS",canResume)&&<button disabled={busy} onClick={()=>{if(window.confirm("Продолжить создание недостающих карточек и связей в Kaneo?"))run("CARDS");}}>Продолжить создание карточек</button>}
  </div>:<p>Восстановление доступно оператору.</p>}
  <details><summary>Диагностика операции</summary><code>{w.failureCode}</code>
   {events.map((e,i)=><div key={i}><small>{e.at} · {e.phase} · {e.reference} · {e.operation}</small></div>)}
  </details>
 </section>;
}
