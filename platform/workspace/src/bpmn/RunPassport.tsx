import {RunPractice} from "./RunPractice";
import {configurationOpen,rejectedDraft,budgetPause} from "./story-context";
import {useState} from "react";
import type {AuthoringConnection} from "./authoring-api";
import * as R from "./runtime-api";
import {availability,collaboration,counters,roleUsage,reviewCycle} from "./run-passport";

import {artifactNames,roles,opLabel} from "./RuntimeRoute";
import {StorySettings} from "./StoryContextPanel";
import {ApiFailure,errorText} from "../api";
import {defaults,resumeBudgets,memorySaveError} from "./story-context";
import "./run-passport.css";

const num=(n:number|null)=>n===null?"—":n.toLocaleString("ru-RU");
const modes:Record<string,string>={LEGACY:"Выключена",COMPACT:"По ролям",FULL:"Полная"};
export function Tokens({rows}:{rows:R.Usage[]}){
 const t=counters(rows);
 return <details open><summary>Токены · {t.known?num(t.total):"нет замеров"}</summary>
  <p>Учтено ответов с измерениями — {t.known} из {t.calls} зарегистрированных. Учтены и старые ответы с замерами. Вызовы без замера в сумму не входят.</p>
  {rows.length>0&&<div className="passport-scroll"><table><thead><tr><th>Этап и роль</th><th>Вызовы</th><th>Вход</th><th>Из кеша</th><th>Выход</th></tr></thead>
  <tbody>{roleUsage(rows).map((r,i)=><tr key={i}><td>{artifactNames[r.stage]??r.stage} · {roles[r.role]??r.role}<small>{r.operation==="consultation"?"Консультация":r.operation==="artifact.part"?"Сборка документа":r.operation==="context.expand"?"Дозапрос пунктов":opLabel(r.operation)}{r.model?" · "+r.model:""}</small></td>
   <td>{num(r.calls)}</td><td>{num(r.input)}</td><td>{num(r.cached)}</td><td>{num(r.output)}</td></tr>)}</tbody>
  <tfoot><tr><th>Измерено</th><td>{t.known}</td><td>{num(t.known?t.input:null)}</td><td>{num(t.cached)}</td><td>{num(t.known?t.output:null)}</td></tr></tfoot></table></div>}
  {t.cached!==null&&<p>Вход без кеша — {num(t.input-t.cached)} · из кеша — {num(t.cached)} · выход — {num(t.output)}. Это объём обработки, не расход лимита подписки.</p>}
  <small>Кеш входит во входные токены. Повторно использованные заключения не вызывают модель.</small>
 </details>;
}
function Documents({connection,id,pin}:{connection:AuthoringConnection;id:string;pin:string}){
 const [items,set]=useState<R.Knowledge[]>(),[loading,wait]=useState(false),[error,fail]=useState(false);
 async function load(){
  if(items||loading)return;
  wait(true);fail(false);
  try{set(await R.knowledge(connection,id));}catch{fail(true);}finally{wait(false);}
 }
 return <details onToggle={e=>{if(e.currentTarget.open)void load();}}><summary>Закреплённые знания{items?" · "+items.length:""}</summary>
  {loading&&<p>Загружаем состав пакета…</p>}
  {error&&<p>Сервис знаний недоступен или пакет не подтверждён. <button onClick={()=>void load()}>Повторить чтение</button></p>}
  {items?.map((row,i)=><p key={i}><b>{row.documentId}</b> · редакция {row.revision}<small>Согласование · {row.approvalRef}</small></p>)}
 </details>;
}
export function RunPassport({detail,connection,busy,editable,canManage=false,onUpdated}:{canManage?:boolean;detail:R.Detail;connection:AuthoringConnection;busy:boolean;editable:boolean;onUpdated:(d:R.Detail)=>void}){
 const [preview,selectModel]=useState<{pin:string;shared:number;legacy:number}>();
 const [config,set]=useState<Record<string,unknown>>({...defaults,contextMode:"COMPACT",strategy:"SHADOW"});
 const [pending,wait]=useState(false),[error,fail]=useState(""),[show,toggle]=useState(false);
 const [confirmed,confirmDraft]=useState("");
 const p=detail.passport,snapshot=detail.project?.snapshot,s=snapshot?.settings,practice=s?.practice;
 if(!p&&!snapshot)return null;
 const pendingSteps=detail.work.filter(w=>!["COMPLETE","CANCELLED"].includes(w.state));
 const configurable=!!p&&configurationOpen(p.availability,pendingSteps);
 const version=detail.practiceVersion??0,latest=detail.latestPracticeVersion??0;
 const drafts=pendingSteps.filter(w=>{
  const status=detail.agentStatus?.[w.taskId];
  return !!status?.total||!!status?.parked;
 });
 const partial=drafts.length>0;
 const draft=drafts[0],status=draft&&detail.agentStatus?.[draft.taskId];
 const step=draft&&detail.route?.steps.find(s=>s.id===draft.activityId);
 const changeFormat=partial&&((p?.policy.strategy==="OBJECT")!==(config.strategy==="OBJECT"));
 const approvalKey=changeFormat?JSON.stringify([p?.checkpoint,draft.taskId,config.strategy]):"";
 const legacy=p?.policy.contextMode==="LEGACY";
 const updating=show&&editable&&configurable;
 const paused=pendingSteps.filter(budgetPause).map(w=>{
  const node=detail.route?.steps.find(s=>s.id===w.activityId);
  const stage=node?.artifactType;
  return {task:w.taskId,name:stage&&artifactNames[stage]||node?.name||"Текущее задание",
   budgets:resumeBudgets(p?.usage??[],p?.pausedTaskKeys?.[w.taskId],stage,updating?config:p?.policy??{})};
 });
 const blocked=paused.some(task=>task.budgets.some(row=>row.blocked));
 function updatePolicy(next:Record<string,unknown>){fail("");set(next);}

 async function applyVersion(){
  if(!p||pending||busy||!canManage||!configurable||version>=latest)return;
  wait(true);fail("");
  try{onUpdated(await R.pinPractice(connection,detail.instance.id,p.checkpoint,version,latest));}
  catch(e){fail(e instanceof ApiFailure&&e.code==="bpmn-benchmark-no-match"?memorySaveError(e.code)??"Проверьте доступность профиля модели.":
   "Версия не применена. Обновите запуск и проверьте состояние задания.");}
  finally{wait(false);}
 }
 const completed=detail.work.filter(w=>w.state==="COMPLETE").length;
 const cycle=reviewCycle(detail.work,detail.route?.steps??[]);
 const policies=collaboration(detail.route?.steps??[]);
 async function previewModel(){
  wait(true);fail("");
  try{
   const f=await R.productGraph(connection,detail.instance.id);
   selectModel({pin:f.version+":"+f.head,shared:f.nodes.filter(n=>n.share&&!f.stale[n.key]).length,
    legacy:f.nodes.filter(n=>n.source.startsWith(detail.instance.id+"/")&&n.kind!=="FILE").length});
  }catch{fail("Не удалось прочитать модель этого проекта.");}finally{wait(false);}
 }
 async function activate(){
  if(!p||pending||busy||!editable)return;
  wait(true);fail("");
  try{
   if(changeFormat&&(confirmed!==approvalKey||pendingSteps.length!==1))return;
   const next=await R.enableMemory(connection,detail.instance.id,p.checkpoint,config,changeFormat?draft.taskId:undefined);
   onUpdated(next);toggle(false);
  }catch(e){
   const message=e instanceof ApiFailure?memorySaveError(e.code):undefined;
   fail((changeFormat?"Формат не переключён. ":"Настройки не сохранены. ")+(message??errorText(e)));
  }
  finally{wait(false);}
 }
 return <details className="run-passport story-board" open>
  <summary>Паспорт запуска · {s?.name??"Базовая конфигурация"} · {snapshot?.version?"версия "+snapshot.version:"базовый"}</summary>
  {cycle&&<p><b>{artifactNames[cycle.stage]??cycle.stage} · правок по итогам обсуждения — {cycle.count} из {cycle.rounds}.</b>{" "}
   {cycle.operation==="collective.review"?"Редакцию проверяют "+cycle.peers.map(r=>roles[r]??r).join(", ")+". ":cycle.operation.startsWith("human.")?"Ожидается ответ человека. ":""}
   Возврат на доработку начинает новый цикл проверки этого документа.</p>}
  {!!p?.replies?.length&&<details><summary>Переданные ответы по документам ({p.replies.length})</summary>
   {p.replies.map(r=><p key={r.taskId} style={{whiteSpace:"pre-wrap"}}><b>{artifactNames[r.type]??r.type} · {r.actor}</b><br/>{r.answer}</p>)}
  </details>}
  <div className="passport-grid">
   {s&&<div><small>Репозиторий</small><b>{s.github.repository}</b></div>}
   {p&&<div><small>Паспортов ролей</small><b>{Object.keys(p.contracts).length}</b></div>}
   <div><small>Общая память</small><b>{p?p.policy.strategy==="OBJECT"?"Объектная сборка":p.policy.strategy==="GRAPH"?"По связям":p.policy.strategy==="SHADOW"?"Сравнение":modes[p.policy.contextMode]:"нет данных"}</b></div>
  </div>
  {p&&<>
   <h3 id="run-memory">Настройки общей памяти</h3>
   {paused.map(({task,name,budgets})=><section className="notice" key={task}>
    <strong>{name} · пауза по бюджету токенов</strong>
    <p>В общий расход входят новый вход, кеш и выход всех вызовов. Отдельные лимиты проверяются независимо.</p>
    <div className="passport-scroll"><table><thead><tr><th>Бюджет</th><th>Потрачено</th><th>{updating?"Выбрано":"Лимит"}</th><th>Для продолжения</th></tr></thead>
    <tbody>{budgets.map(row=><tr key={row.key}>
     <td>{row.label}{row.reserve>0&&<small> · резерв {num(row.reserve)}</small>}</td><td>{row.available?(row.unknown?"≥ ":"")+num(row.total):"Нет разбивки"}</td>
     <td>{row.limit?num(row.limit):"Без ограничения"}</td>
     <td>{!row.limit?"Не ограничивает":!row.available?"Проверит сервер":!row.blocked?"Достаточно":
      row.unknown?<strong>Без замера · {row.unknown}. Числовой лимит проверить нельзя.</strong>:
      <strong>Нужно больше {num(row.total)}</strong>}
      {updating&&row.blocked&&<div>{row.suggested?
        <button type="button" disabled={pending||busy} onClick={()=>updatePolicy({...config,[row.key]:String(row.suggested)})}>Выбрать {num(row.suggested)}</button>:
        <button type="button" disabled={pending||busy} onClick={()=>{const next={...config};delete next[row.key];updatePolicy(next);}}>Снять этот лимит</button>}</div>}
     </td>
    </tr>)}</tbody></table></div>
    {updating&&<small>Выбор действует после сохранения и применяется к последующим заданиям запуска. Снятый лимит больше не останавливает расход.</small>}
   </section>)}
   {p?.policy.mcpReads&&<p className="notice">MCP включён · до {p.policy.mcpReads} обращений за вызов. Запись через проверку редакции.</p>}
   <p role="status">{availability[p.availability]}{" "}
    {p.activation?"Изменены для этого запуска.":Object.keys(s?.memory??{}).length?"Заданы в паспорте проекта.":"Источник настроек — опубликованный процесс."}</p>
   {p.activation&&<small>Настроил {p.activation.actor} · {new Date(p.activation.createdAt).toLocaleString("ru-RU")}</small>}
   {status&&<p className="notice">Черновик · {step?.artifactType&&artifactNames[step.artifactType]||step?.name||"Текущее задание"}.
     {!!status.total&&<> {p.policy.strategy==="OBJECT"?"Сохранено порций "+status.filled:"Сохранено частей "+status.filled+" из "+status.total}.</>}
     {status.parked&&" Сохранён черновик другого формата. Вернуться к нему можно до завершения задания."}</p>}
   {!editable?<p className="notice">Доступен просмотр. Настройки меняет оператор процесса.</p>:
    !configurable?<p className="notice">Доступен просмотр. Изменения разрешены при ожидании человека, остановке по бюджету или подтверждённом отклонении ответа агента.</p>:
    <button type="button" disabled={busy||pending} aria-expanded={updating} onClick={()=>{
      if(!show)set(legacy?{...defaults,contextMode:"COMPACT",strategy:"GRAPH"}:{...defaults,...p.policy});
      selectModel(undefined);confirmDraft("");toggle(!show);fail("");
    }}>{updating?"Отменить правки":legacy?"Включить общую память":"Изменить настройки памяти"}</button>}
   {pendingSteps.some(rejectedDraft)&&<p className="notice">Ответ отклонён. Изменение настроек не расходует попытку. Для продолжения отдельно подтвердите повтор на вкладке «Сейчас».</p>}
   {(!legacy||updating)&&<fieldset disabled={!updating||busy||pending} className="memory-controls">
    {p.policy.modelPin&&<p>Подключена модель · {p.policy.modelPin==="launch"?"исходный снимок":"v"+p.policy.modelPin.split(":")[0]+" · "+p.policy.modelPin.split(":")[1].slice(0,12)}</p>}
    {updating&&snapshot?.projectId&&config.strategy==="OBJECT"&&<section className="notice">
     <strong>Формальная модель продукта</strong>
     {partial?<p>Сначала завершите сохранённый черновик.</p>:<>
      <p>Новые этапы получают объекты из принятых зависимостей. Справочные правила проекта фиксируются на выбранной версии. Редакции и решения сохраняются.</p>
      <button type="button" onClick={()=>void previewModel()}>Проверить модель проекта</button>
      {preview&&<p>Версия {preview.pin.split(":")[0]} · объектов запуска {preview.legacy} · доступно через MCP из проекта {preview.shared}
       <button type="button" onClick={()=>set({...config,modelPin:preview.pin})}>Подключить эту версию</button></p>}
      {typeof config.modelPin==="string"&&<button type="button" onClick={()=>{const copy={...config};delete copy.modelPin;set(copy);}}>Отключить формальные поля и вернуть исходный снимок</button>}
      {config.modelPin!==p.policy.modelPin&&<p>После сохранения · {typeof config.modelPin==="string"?config.modelPin==="launch"?"модель запуска":"модель v"+config.modelPin.split(":")[0]:"исходный снимок"}</p>}
     </>}
    </section>}
    <StorySettings settings={updating?config:p.policy} onChange={updatePolicy} live/>
    {updating&&<>
     {pendingSteps.some(budgetPause)&&<p className="notice">{blocked?"Исправьте отмеченные лимиты в таблице выше.":"После сохранения и проверки сервером выполнение возобновится."}</p>}
     {changeFormat?<div className="notice">
       <strong>Смена формата текущего задания</strong>
       <p>{status?.parked?"Вернём отложенный черновик выбранного формата.":"В новом формате сборка текущего документа начнётся заново."} При изменении исходных данных повторное использование частей может быть недоступно. После завершения или отмены задания временные черновики удаляются.</p>
       {pendingSteps.length===1?<label><input type="checkbox" checked={confirmed===approvalKey}
         onChange={e=>confirmDraft(e.target.checked?approvalKey:"")}/> {status?.total?"Отложить текущий черновик и сменить формат":"Вернуться к отложенному черновику"}</label>:<p>Дождитесь завершения параллельных заданий.</p>}
     </div>:partial&&<p className="notice">При изменении исходного контекста может потребоваться новая сборка.</p>}
     <p>Выполненные задания ({completed}) и согласования сохранятся.</p>
     <button type="button" className="primary" disabled={blocked||changeFormat&&(confirmed!==approvalKey||pendingSteps.length!==1)} onClick={()=>void activate()}>{pending?"Сохраняем…":"Сохранить настройки"}</button>
    </>}
   </fieldset>}
   {error&&<p role="alert">{error}</p>}
   <h3>Версия настроек цифровых двойников</h3>
   <p>В запуске · {version||"стандарт"} · В команде · {latest||"стандарт"}. Редактирование доступно в разделе «Цифровые двойники».</p>
   {pendingSteps.map(w=>{const pin=detail.draftVersions?.[w.taskId];if(pin==null)return null;
     const a=detail.agentStatus?.[w.taskId];
     return <p className="notice" key={w.taskId}>Черновик закреплён за версией {pin||"стандарт"} · сохранено порций {a?.pages??0}{a?.parked?" · есть отложенная сборка":""}. Следующие задания используют версию {version}.</p>;
   })}
   {version>0&&<details><summary>Настройки этого запуска</summary><RunPractice key={version} version={version} connection={connection}/></details>}
   {latest>version&&<details><summary>Посмотреть версию {latest} и применить к запуску</summary>
     <RunPractice key={latest} version={latest} connection={connection}/>
     <p>Новые настройки применятся со следующего задания. Выполненные этапы и решения сохранятся.</p>
     {partial&&<p>Порции и отложенные черновики сохранятся. Начатые сборки продолжатся на своих версиях. Новые правила вступят в силу для следующих заданий.</p>}
     {canManage&&configurable?
      <button type="button" disabled={pending||busy||show} onClick={()=>void applyVersion()}>Применить версию {latest} к этому запуску</button>:<p>Нужны права оператора и остановка в точке изменения настроек.</p>}
   </details>}
   <details><summary>Паспорта ролей и модели · {Object.keys(p.contracts).length}</summary>
    <p>{detail.instance.state==="ACTIVE"?"Новые задания используют текущий каталог. Завершённые задания сохраняют свои версии.":"Версия в каталоге показана для сравнения. История запуска сохранена."}</p>
    {Object.entries(p.contracts).map(([k,c])=>{
     const initial=snapshot?.contracts?.[k],executor=k==="frontend"?"developer":k,model=s?.models[executor];
     const original=practice?.roles[k];
     const version=initial?.version??original?.version;
     const names=[...new Set(p.usage.filter(r=>r.role===executor&&r.model).map(r=>r.model))];
     return <article key={k}><b>{k==="frontend"?"Фронтенд-разработчик":roles[k]??k}</b>
      <small>При старте · {version?"v"+version:"версия не записана"} · В каталоге сейчас · v{c.version}</small>
      {c.mission&&<p>{c.mission}</p>}
      {initial&&initial.sha256!==c.sha256&&<details><summary>История паспорта</summary>
        {original&&<p>{original.mission}</p>}<small className="wrap">При старте · {initial.sha256}</small>
        <small className="wrap">Сейчас · {c.sha256}</small></details>}
      <p>Специализация · {s?.focus[executor]||"базовая"}</p>
      {model&&<small>Профиль {model.profile} · {model.revision}</small>}
      <small>Имя модели в настройках шлюза · {names.join(", ")||"не передано"}</small>
      {c.outputs&&<small>Артефакты · {c.outputs.map(key=>artifactNames[key]??key).join(", ")}</small>}
     </article>;
    })}
   </details>
   <details><summary>Навыки при запуске · {practice?"отдельный каталог":"базовый набор"}</summary>
    {!practice&&<p>На старте список навыков не фиксировался. Для новых заданий используется базовый набор.</p>}
    {practice&&Object.entries(practice.skills).map(([key,value])=><p key={key}><b>{artifactNames[key]??key} · v{value.version}</b> · {value.role==="*"?"Команда":roles[value.role]}<small>{value.instruction}</small></p>)}
   </details>
   {p.contextId&&<Documents key={p.contextId} connection={connection} id={detail.instance.id} pin={p.contextId}/>}
   <details><summary>Взаимодействие и доступные механизмы</summary>
    <p>Обработка ответов модели · подключена. Консолидация решений · {p.collective?"подключена":"нет коллективного этапа"}.</p>
    {p.policy.contextMode!=="LEGACY"&&<p>Адресное ревью · {p.policy.targetedReview==="false"?"выключено":"включено"}. Проверка автором замечания · {p.policy.verifyChanges==="false"?"выключена":"включена"}.</p>}
    {p.policy.fullStages&&<small>Полный контекст · {p.policy.fullStages.split(",").map(k=>artifactNames[k]??k).join(", ")}</small>}
    {policies.map(r=><p key={r.stage}><b>{artifactNames[r.stage]??r.stage}</b> · {roles[r.owner]??r.owner}<small>Рецензенты · {r.peers.map(k=>roles[k]??k).join(", ")} · раундов до {r.rounds}</small></p>)}
   </details>
  </>}
  {practice&&<><h3>Назначение проекта</h3><p>{practice.purpose}</p><p>{practice.technology}</p></>}
 </details>;
}
