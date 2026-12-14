import {changePolicy,contextSummary,defaults} from "./story-context";
import {artifactNames,roles} from "./RuntimeRoute";
import type {Detail} from "./runtime-api";
import "./story-context.css";

export const artifactStates:Record<string,string>={DRAFT:"Черновик",VALIDATED:"Проверено",VALIDATION_FAILED:"Ошибка проверки",AWAITING_APPROVALS:"Согласование",ACCEPTED:"Принято",PUBLISHED:"Завершено в Kaneo",REWORK:"На доработку",REJECTED:"Отклонено",SUPERSEDED:"Заменено",STALE:"Устарели зависимости"};

export function StorySettings({settings,onChange,live=false}:{live?:boolean;settings:Record<string,unknown>;onChange:(next:Record<string,unknown>)=>void}){
 const mode=String(settings.contextMode??"LEGACY");
 const stages=new Set(String(settings.fullStages??"").split(",").filter(Boolean));
 const change=(key:string,value:string)=>onChange(changePolicy(settings,key,value));
 return <fieldset className="story-config"><legend>Совместная работа · SDLC</legend>
  <small>Для коллективной подготовки SDLC v4 и v5</small>
  <label>Контекст всей истории<select value={mode} onChange={e=>change("contextMode",e.target.value)}>
   {!live&&<option value="LEGACY">Исходные настройки процесса</option>}
   <option value="COMPACT">Компактный по роли и связям</option>
   <option value="FULL">Полный с общей памятью</option>
  </select></label>
  {mode!=="LEGACY"&&<>
   <small>{mode==="COMPACT"?"При адресных правках команда получает связанные пункты и индекс остальных. Для общего ревью сохраняется полное ТЗ.":"Все доступные материалы передаются без сокращения зависимостей."}</small>
   {mode==="COMPACT"&&<details><summary>Всегда полный контекст · {stages.size} из {Object.keys(artifactNames).length}</summary>
    {Object.entries(artifactNames).map(([id,title])=><label key={id} className="story-stage">
     <input type="checkbox" checked={stages.has(id)} onChange={e=>{
      const next=new Set(stages);
      if(e.target.checked)next.add(id);else next.delete(id);
      change("fullStages",[...next].sort().join(","));
     }}/>{title}
    </label>)}
   </details>}
   <label>Лимит запроса, байт UTF-8<select value={String(settings.inputBytes??defaults.inputBytes)} onChange={e=>change("inputBytes",e.target.value)}>
    {[32000,64000,120000,180000,240000].map(n=><option key={n} value={n}>{n.toLocaleString("ru-RU")}</option>)}
   </select></label>
   <small>При превышении лимита вызов остановится. Обязательные данные сохранятся.</small>
   <label>Ответ на ревью или консультацию, токенов<select value={String(settings.reviewTokens??defaults.reviewTokens)} onChange={e=>change("reviewTokens",e.target.value)}>
    {[512,1024,2048,4096,8192].map(n=><option key={n}>{n}</option>)}
   </select></label>
   <label>Адресное ревью<select value={String(settings.targetedReview??defaults.targetedReview)} onChange={e=>change("targetedReview",e.target.value)}>
    <option value="true">По связям и замечаниям</option><option value="false">Все правки команды</option>
   </select></label>
   {mode==="COMPACT"&&settings.targetedReview!=="false"&&<small>При локальных уточнениях плана автор замечания проверяет исправление. Для незатронутых ролей возможно повторное использование чистого заключения при включённом подтверждении.</small>}
   <label>Подтверждение исправлений<select value={String(settings.verifyChanges??defaults.verifyChanges)} onChange={e=>change("verifyChanges",e.target.value)}>
    <option value="true">Требовать от автора замечания</option><option value="false">Обычное повторное ревью</option>
   </select></label>
   <small>Обязательные роли и согласования остаются. {live?"Настройки применятся со следующего вызова в этом запуске.":"Настройки действуют с новой публикации."}</small>
  </>}
 </fieldset>;
}

export function StoryContextPanel({detail}:{detail:Detail}){
 const s={...contextSummary(detail.work),...(detail.passport?{policy:detail.passport.policy}:{})};
 if(!s.policy||s.policy.contextMode==="LEGACY")return null;
 const measured=s.calls.filter(c=>c.boardBytes!==undefined);
 const totals=measured.reduce((sum,c)=>({before:sum.before+c.originalBytes,after:sum.after+c.requestBytes,board:sum.board+(c.boardBytes??0)}),{before:0,after:0,board:0});
 const n=(v:number)=>v.toLocaleString("ru-RU");
 return <details className="story-board">
  <summary>Общая память · {s.policy.contextMode==="COMPACT"?"по ролям":"полная"} · {s.calls.length} вызовов · {n(s.bytes)} Б · повторно использовано заключений {s.reused}
    {s.original>0&&<> · объём запросов {s.bytes>s.original?"+":""}{(100*(s.bytes-s.original)/s.original).toFixed(1)}%</>}</summary>
  <p>{detail.artifacts.length} редакций · повторно использовано заключений {s.reused}</p>
  {s.reused===0&&s.calls.length>0&&<p>Готовых заключений без нового вызова не применялось. Для повторного использования проверяются редакция, роль, зависимости, обсуждение и настройки модели. Отдельно проверяются локальные правки задач декомпозиции.</p>}
  {measured.length>0&&<p><strong>После обновления · {measured.length} из {s.calls.length} вызовов</strong><br/>
    До обработки {n(totals.before)} Б → после {n(totals.after)} Б. Из них общие данные истории занимают {n(totals.board)} Б до экранирования JSON.</p>}
  {s.carried.length>0&&<details><summary>Пропущено вызовов по незатронутым задачам · {s.carried.length}</summary>
   {s.carried.map(c=><p key={c.task}>{roles[c.role]??c.role} · правки в других задачах · {c.changes.join(", ")}</p>)}
  </details>}
  <details><summary>Редакции и зависимости</summary>
   {detail.artifacts.length===0&&<p>Пока нет редакций.</p>}
   {detail.artifacts.slice().reverse().map(({revision:r,controls,status})=>{
    const deps=new Set(controls.flatMap(c=>Object.keys(c.dependencies??{})));
    return <p key={r.id}><strong>{artifactNames[r.type]??r.type} · v{r.version}</strong> · {artifactStates[status]??status}
      {deps.size>0&&<><br/>Зависит от {[...deps].map(t=>artifactNames[t]??t).join(", ")}</>}
    </p>;
   })}
  </details>
  {s.original>0&&<p><strong>{s.bytes===s.original?"Объём запросов не изменился":(s.bytes>s.original?"Запросы выросли на ":"Запросы сократились на ")+n(Math.abs(s.bytes-s.original))+" Б ("+(100*Math.abs(s.bytes-s.original)/s.original).toFixed(1)+"%)"}</strong> · Сравнение размеров перед отправкой, без учёта кеша модели.</p>}
  <p>Запросы до обработки {n(s.original)} Б, после {n(s.bytes)} Б. Узлов в виде индекса {s.indexed}. Учтены успешные задания агентов без консультаций.</p>
  <small>Лимит запроса {s.policy.inputBytes??defaults.inputBytes} Б · ответ рецензента до {s.policy.reviewTokens??defaults.reviewTokens} токенов. Размеры запросов измерены в байтах.</small>
  {s.calls.slice().reverse().map(c=><details key={c.task}>
    <summary>{artifactNames[c.type]??c.type} · {roles[c.role]??c.role} · {n(c.requestBytes)} Б {c.checks.length>0&&"· проверок "+c.checks.length}</summary>
    <p>{c.mode==="FULL"?"Полный":"Компактный"} · снимок {c.storyRevision.slice(0,12)} · исходный запрос {n(c.originalBytes)} Б · лимит ответа {c.outputBudget} токенов</p>
    <p>Пунктов в индексе · {c.indexedNodes} · решений из принятых этапов · {c.inheritedDecisions??0}{c.boardBytes!==undefined&&<> · общие данные {n(c.boardBytes)} Б</>}</p>
    {c.checks.map(v=><p key={v.id}><strong>{v.target} · {v.status==="VERIFIED"?"Подтверждено":"Открыто"}</strong> — {v.reason}</p>)}
  </details>)}
 </details>;
}
