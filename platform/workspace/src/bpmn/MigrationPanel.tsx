import {useState} from "react";
import {errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import * as R from "./runtime-api";

const roles:Record<string,string>={ANALYST:"Аналитик",ARCHITECT:"Архитектор",QA:"QA",PRODUCT:"Владелец продукта",AGENT_ARCHITECT:"Цифровой архитектор"};
const errors:Record<string,string>={
 "bpmn-migration-source-not-exact":"Опубликованная схема отличается от библиотечной. Автоматический перенос остановлен, процесс остаётся на прежней схеме.",
 "bpmn-migration-checkpoint-not-supported":"Перенос доступен на совместимом шаге согласования после успешной проверки.",
 "bpmn-migration-not-single-wait":"Перенос допустим только при одной ожидающей задаче без незавершённых вызовов.",
 "bpmn-migration-review-not-proven":"Не подтверждено согласование по точной редакции.",
 "bpmn-migration-validation-not-proven":"Не подтверждён результат автоматической проверки этой редакции.",
 "bpmn-migration-preview-changed":"Состояние изменилось. Повторите проверку переноса.",
 "bpmn-migration-target-history-mapping":"Контракты уже исполненных заданий несовместимы с целевой схемой.",
 "bpmn-migration-flowable-validation":"Flowable не подтвердил возможность миграции.",
 "bpmn-migration-target-not-exact-v2":"Целевая публикация не соответствует целевой библиотечной версии."
};
function explain(e:unknown){const raw=errorText(e);const found=Object.keys(errors).find(k=>raw.includes(k));return found?errors[found]+" "+raw:raw;}
export function MigrationPanel({connection,detail,editable,onMigrated}:{connection:AuthoringConnection;detail:R.Detail;editable:boolean;onMigrated:(row:R.Detail)=>void}){
 const [preview,setPreview]=useState<R.MigrationPreview|null>(null),[busy,setBusy]=useState(false),[error,setError]=useState(""),[reason,setReason]=useState("Сохранение проверенной редакции и решений при обновлении маршрута согласования");
 const pending=detail.work.filter(w=>["PENDING","CLAIMED","UNKNOWN"].includes(w.state));
 const current=pending.length===1?pending[0]:undefined;
 const step=detail.route?.steps.find(s=>s.id===current?.activityId);
 const oldRoute=!detail.route?.steps.some(s=>s.operation==="approval.plan");
 const collectiveUpgrade=!!detail.route?.steps.some(s=>s.operation==="agent.review")&&!detail.route?.steps.some(s=>s.operation==="collective.review");
 const teamUpgrade=!oldRoute&&!detail.route?.steps.some(s=>s.operation==="agent.review"||s.operation==="collective.review");
 const finalUpgrade=!!detail.route?.steps.some(s=>s.operation==="collective.review")&&!detail.route?.steps.some(s=>s.operation==="stage.register");
 const targetVersion=finalUpgrade?"v5":collectiveUpgrade?"v4":teamUpgrade?"v3":"v2";
 const eligible=editable&&detail.instance.state==="ACTIVE"&&detail.publication.profile.startsWith("PRODUCT_")&&
  current?.state==="PENDING"&&(finalUpgrade&&!!step?.collectivePolicy&&["human.review","human.decide"].includes(current.operation)||
  step?.artifactType==="requirements"&&
  ((teamUpgrade||collectiveUpgrade)&&["human.review","human.decide"].includes(current.operation)||
   oldRoute&&current.operation==="human.decide"&&["analyst","architect"].includes(step.role)&&current.activityId.endsWith("_approve_"+step.role)&&!detail.migrations?.length));
 async function prepare(){
  setBusy(true);setError("");setPreview(null);
  try{setPreview(await R.prepareMigration(connection,detail.instance.id));}catch(e){setError(explain(e));}finally{setBusy(false);}
 }
 async function migrate(){
  if(!preview||!reason.trim()||busy)return;
  if(!window.confirm("Перевести этот же экземпляр на BPMN "+targetVersion+"? Существующая User Story, артефакты и решения сохраняются. Операция не запускает новую историю."))return;
  setBusy(true);setError("");
  try{onMigrated(await R.executeMigration(connection,detail.instance.id,preview,reason.trim()));setPreview(null);}catch(e){setError(explain(e));}finally{setBusy(false);}
 }
 return <>{!!detail.migrations?.length&&<section className="artifact-document migration-panel"><h3>История перехода BPMN</h3>{detail.migrations.map(m=><div key={m.id}><p><strong>Перенос выполнен</strong> · {m.createdAt.slice(0,16).replace("T"," ")} · {m.actor}</p><p>{m.reason}</p><p>Ревью и PASS сохранены. Новая публикация действует в том же экземпляре.</p><details><summary>Точные идентификаторы миграции</summary><dl><dt>Прежняя публикация</dt><dd className="mono wrap">{m.sourcePublicationId}</dd><dt>Новая публикация</dt><dd className="mono wrap">{m.targetPublicationId}</dd><dt>Ревью</dt><dd>{m.legacyReviewTaskId}</dd><dt>Валидация</dt><dd>{m.validationTaskId}</dd><dt>SHA-256 редакции</dt><dd className="mono wrap">{m.artifactSha256}</dd></dl></details></div>)}</section>}
 {eligible&&<section className="artifact-document migration-panel"><span className="eyebrow">Управляемая миграция</span><h2>Перенести действующий процесс на BPMN {targetVersion}{finalUpgrade?" · итоговые решения и передача замечаний":collectiveUpgrade?" · коллективная подготовка SDLC":teamUpgrade?" · командное ревью":""}</h2><p>Подготовить новую публикацию из проверяемой библиотечной схемы и перенести текущий экземпляр. Задачи Kaneo, ТЗ, замечания и решения не создаются повторно.</p>
 {!preview&&<button className="primary" disabled={busy} onClick={()=>void prepare()}>{busy?"Проверяем совместимость…":"Подготовить BPMN "+targetVersion+" и проверить перенос"}</button>}
 {error&&<p className="notice error" role="alert">{error}</p>}
 {preview&&<><p className="notice">Проверка совместимости Flowable пройдена. Текущий экземпляр ещё не изменён.</p>
 <dl><dt>Текущее задание</dt><dd>{step?.name??current?.operation}</dd><dt>Точка переноса</dt><dd>{finalUpgrade?"То же задание и исполнитель":teamUpgrade||collectiveUpgrade?"Заключение цифрового архитектора":"Определение необходимых согласований"}</dd><dt>Следующий исполнитель</dt><dd><strong>{roles[preview.nextRole]??preview.nextRole}</strong></dd><dt>Завершённых заданий сохраняется</dt><dd>{preview.completedCount}</dd><dt>Задача Kaneo (сохраняется)</dt><dd className="mono wrap">{preview.kaneoTaskId}</dd><dt>Редакция документа</dt><dd className="mono wrap">{preview.artifactSha256}</dd></dl>
 <p className="muted tiny">Ранее выполненное ревью человека засчитывается только для той же самой редакции, успешно прошедшей автоматическую проверку. При новых изменениях оно не переносится.</p>
 <label>Причина миграции<textarea value={reason} maxLength={1000} disabled={busy} rows={2} onChange={e=>setReason(e.target.value)}/></label>
 <div className="actions"><button className="primary" disabled={busy||!reason.trim()} onClick={()=>void migrate()}>{busy?"Выполняется перенос…":"Перенести текущий экземпляр"}</button><button disabled={busy} onClick={()=>{setPreview(null);setError("");}}>Отмена</button></div>
 </>}</section>}</>;
}
