import {uniqueWork} from "./runtime-work";
import {qualitySamples} from "./cost-comparison";
import {CostComparison} from "./CostComparison";
import {epochLabel,componentLabels} from "./story-context";
import {InferenceReport} from "./InferenceReport";
import {inferenceReport,objectCosts,stageCosts,budgetTotals,changePolicy,contextSummary,defaults} from "./story-context";
import {artifactNames,roles} from "./RuntimeRoute";
import type {Detail} from "./runtime-api";
import "./story-context.css";

export const artifactStates:Record<string,string>={DRAFT:"Черновик",VALIDATED:"Проверено",VALIDATION_FAILED:"Ошибка проверки",AWAITING_APPROVALS:"Согласование",ACCEPTED:"Принято",PUBLISHED:"Этап завершён",REWORK:"На доработку",REJECTED:"Отклонено",SUPERSEDED:"Заменено",STALE:"Устарели зависимости"};

export function StorySettings({settings,onChange,live=false,project=false}:{project?:boolean;live?:boolean;settings:Record<string,unknown>;onChange:(next:Record<string,unknown>)=>void}){
 const choices=(key:string,values:number[])=>{
   const current=Number(settings[key]);
   return Number.isInteger(current)&&current>0&&!values.includes(current)?[current,...values]:values;
 };
 const mode=String(settings.contextMode??"LEGACY");
 const reserves=Object.fromEntries(String(settings.stageReserves??"").split(",").filter(Boolean).map(row=>row.split("=")));
 const earmarked=Object.values(reserves).reduce<number>((sum,n)=>sum+Number(n),0);
 const timeouts=Object.fromEntries(String(settings.stageTimeouts??"").split(",").filter(Boolean).map(row=>row.split("=")));
 const stages=new Set(String(settings.fullStages??"").split(",").filter(Boolean));
 const change=(key:string,value:string)=>onChange(changePolicy(settings,key,value));
 return <fieldset className="story-config"><legend>Совместная работа · SDLC</legend>
  <small>Для маршрутов SDLC с общей памятью</small>
  <label>Контекст всей истории<select data-field="contextMode" value={mode} onChange={e=>change("contextMode",e.target.value)}>
   {!live&&<option value="LEGACY">Исходные настройки процесса</option>}
   <option value="COMPACT">Компактный по роли и связям</option>
   <option value="FULL">Полный с общей памятью</option>
  </select></label>
  {mode!=="LEGACY"&&<>
   <details><summary>Время работы Codex по этапам</summary>
    <p>Один вызов длится до 10 минут по умолчанию. События генерации и MCP продлевают ожидание до предела этапа. Сохранённые порции доступны после остановки.</p>
    <label>Без активности, секунд<select data-field="idleSeconds" value={String(settings.idleSeconds??300)} onChange={e=>change("idleSeconds",e.target.value)}>
     {[120,180,240,300,450,600,900].map(n=><option key={n}>{n}</option>)}
    </select></label>
    <small>Ожидание ограничено общим временем вызова. Изменения действуют с нового вызова.</small>
    {Object.entries(artifactNames).map(([id,title])=><label key={id}>{title} · секунд
     <select data-field="stageTimeouts" value={timeouts[id]??"600"} onChange={e=>{
      const next={...timeouts,[id]:e.target.value};
      const value=Object.entries(next).filter(([,n])=>n!=="600").map(([k,v])=>k+"="+v).join(",");
      if(value)change("stageTimeouts",value);
      else{const rest={...settings};delete rest.stageTimeouts;onChange(rest);}
     }}>{[180,300,450,600,900].map(n=><option key={n}>{n}</option>)}</select></label>)}
   </details>
   <small>{mode==="COMPACT"?"При адресных правках команда получает связанные пункты и индекс остальных. Для общего ревью сохраняется полное ТЗ.":"Все доступные материалы передаются без сокращения зависимостей."}</small>
   {mode==="COMPACT"&&<label>Стратегия подготовки запроса<select data-field="strategy" value={String(settings.strategy??"ROLE")} onChange={e=>change("strategy",e.target.value)}>
    <option value="ROLE">По роли</option><option value="SHADOW">Сравнить с графом без второго вызова</option><option value="GRAPH">Объектная память по связям, если запрос меньше</option>
    {(live||project||settings.strategy==="OBJECT")&&<option value="OBJECT">Объектная сборка · все этапы SDLC</option>}
   </select></label>}
   {settings.strategy==="OBJECT"&&<p className="notice">Агент добавляет пункты и части файлов в черновик. Сервер сохраняет готовые порции и собирает редакцию перед проверкой. Полный контекст отдельных этапов отключён.</p>}
   {(live||project||settings.mcpReads!=null)&&<>
    <label>Доступ Codex к объектам через MCP<select data-field="mcpReads" value={String(settings.mcpReads??"")} onChange={e=>change("mcpReads",e.target.value)}>
      <option value="" disabled={settings.strategy==="OBJECT"}>Выключен</option>
      {[4,8,16,32].map(v=><option key={v} value={v}>До {v} обращений за вызов модели</option>)}
    </select></label>
    {settings.mcpReads!=null&&<small>{settings.strategy==="OBJECT"?"Запись только в собственный черновик. Чтение паспортов, навыков, знаний, решений и зависимостей.":"Только чтение текущей редакции, разрешённых зависимостей и решений."} До 64 КиБ ответов за вызов. Предыдущие этапы сохранятся.</small>}
   </>}
   {mode==="COMPACT"&&settings.strategy==="GRAPH"&&!settings.mcpReads&&<label><input data-field="expand" type="checkbox" checked={settings.expand==="true"}
     onChange={e=>change("expand",String(e.target.checked))}/> Разрешить автору и рецензенту запросить до 8 скрытых пунктов. Это один дополнительный вызов модели.</label>}
   {mode==="COMPACT"&&<label><input type="checkbox" data-field="adaptive" checked={settings.adaptive==="true"}
     onChange={e=>change("adaptive",String(e.target.checked))}/> Адаптивная память · все этапы SDLC
     <small>Выбор контекста по объёму и связям, проверка изменений, до одного короткого запроса для исправления синтаксиса на ответ. Формат черновика сохраняется.</small></label>}
   {["operationBudget","stageBudget","storyBudget"].map(key=><label key={key}>{key==="operationBudget"?"Лимит на задание со всеми попытками":key==="stageBudget"?"Лимит на каждый этап":"Лимит на весь запуск"}, токенов
     <select data-field={key} value={String(settings[key]??"")} onChange={e=>{
       const next={...settings};if(e.target.value)next[key]=e.target.value;else delete next[key];if(key==="storyBudget"&&!next[key])delete next.stageReserves;onChange(next);
     }}><option value="">Без ограничения</option>
     {choices(key,[50000,100000,250000,500000,1000000,2000000,5000000,10000000]).map(n=><option key={n} value={n}>{n.toLocaleString("ru-RU")}</option>)}</select></label>)}
   {live&&!!settings.storyBudget&&<details><summary>Защитить бюджет отдельных этапов · {earmarked.toLocaleString("ru-RU")}</summary>
    <p>Остальные этапы не смогут израсходовать неиспользованный резерв. Учитываются вызовы с начала запуска. Остаток сохраняется и после приёмки до снятия резерва. Перед каждой порцией учитываем также P90 стоимости вызовов задания.</p>
    {earmarked>Number(settings.storyBudget)&&<p role="alert">Сумма резервов превышает лимит запуска.</p>}
    {Object.entries(artifactNames).map(([id,title])=><label key={id}>{title}
     <select value={reserves[id]??""} onChange={e=>{
      const next={...settings},values={...reserves,[id]:e.target.value};
      const value=Object.entries(values).filter(([,n])=>n).map(([key,n])=>key+"="+n).join(",");
      if(value)next.stageReserves=value;else delete next.stageReserves;
      onChange(next);
     }}><option value="">Общий бюджет</option>
     {[...new Set([Number(reserves[id]??0),10000,25000,50000,100000,250000,500000,1000000])].filter(Boolean).map(n=><option key={n} value={n}>{n.toLocaleString("ru-RU")}</option>)}</select></label>)}
   </details>}
   {live&&<label>Резерв перед вызовом, токенов
    <select value={String(settings.dispatchReserve??"")} onChange={e=>{
     const next={...settings};if(e.target.value)next.dispatchReserve=e.target.value;else delete next.dispatchReserve;onChange(next);
    }}><option value="">Не резервировать</option>
     {choices("dispatchReserve",[5000,10000,25000,50000,100000]).map(n=><option key={n} value={n}>{n.toLocaleString("ru-RU")}</option>)}</select>
    <small>Перед каждой порцией проверяем остаток задания, этапа и запуска. Берём большее из резерва и 90-го процентиля стоимости вызовов задания. Фактический расход может быть выше.</small></label>}
   {live&&<details><summary>Отдельные лимиты на задание · новый вход, кеш и выход</summary>
    <p>Учитываются все порции и попытки задания. Любой достигнутый лимит останавливает следующий вызов. Суммарные лимиты сохраняются.</p>
    {Object.entries(componentLabels).map(([key,label])=><label key={key}>{label}, токенов
     <select data-field={key} value={String(settings[key]??"")} onChange={e=>{
       const next={...settings};if(e.target.value)next[key]=e.target.value;else delete next[key];onChange(next);
     }}><option value="">Без отдельного ограничения</option>
     {choices(key,[5000,10000,25000,50000,100000,250000,500000,1000000,2000000,5000000,10000000]).map(n=><option key={n} value={n}>{n.toLocaleString("ru-RU")}</option>)}</select></label>)}
   </details>}
   <small>Вход с кешем плюс выход по показаниям шлюза, включая предыдущие вызовы запуска. После достижения лимита или при неполных показаниях следующий вызов ждёт оператора. Последний ответ может превысить лимит.</small>
   <label>Повторное использование заключений<select data-field="reuse" value={String(settings.reuse??"true")} onChange={e=>change("reuse",e.target.value)}>
    <option value="true">При совпадении условий</option><option value="false">Только обязательное сохранение решений человека</option>
   </select></label>
   <label>Порог предупреждения, входных токенов<select data-field="tokenBudget" value={String(settings.tokenBudget??"")} onChange={e=>{
    const next={...settings};if(e.target.value)next.tokenBudget=e.target.value;else delete next.tokenBudget;onChange(next);
   }}><option value="">Только лимит байтов</option>{choices("tokenBudget",[8000,16000,32000,64000]).map(v=><option key={v}>{v}</option>)}</select></label>
   <small>Ориентировочно 3 байта на токен. При превышении появится предупреждение. Жёсткий лимит задаётся в байтах.</small>
   {mode==="COMPACT"&&settings.strategy!=="OBJECT"&&<details><summary>Всегда полный контекст · {stages.size} из {Object.keys(artifactNames).length}</summary>
    {Object.entries(artifactNames).map(([id,title])=><label key={id} className="story-stage">
     <input data-field="fullStages" type="checkbox" checked={stages.has(id)} onChange={e=>{
      const next=new Set(stages);
      if(e.target.checked)next.add(id);else next.delete(id);
      change("fullStages",[...next].sort().join(","));
     }}/>{title}
    </label>)}
   </details>}
   {(live||project)&&settings.strategy!=="OBJECT"&&<><label>Пунктов за один запрос при сборке<select data-field="batchNodes" value={String(settings.batchNodes??8)} onChange={e=>change("batchNodes",e.target.value)}>
     {choices("batchNodes",[1,2,4,8]).map(n=><option key={n}>{n}</option>)}
   </select></label>
   <small>Для длинных пунктов уменьшите размер группы. Каждый файл запрашивается отдельно и может поступать по частям. Меньшие группы увеличивают число запросов.</small></>}
   {(live||project)&&<label>Снимок Sandbox на одну проверку<select data-field="sandboxResource" value={String(settings.sandboxResource??"standard")} onChange={e=>change("sandboxResource",e.target.value)}>
     <option value="small">Малый · 2 МиБ</option><option value="standard">Обычный · 8 МиБ</option><option value="large">Большой · 32 МиБ</option>
   </select></label>}
   {(live||project)&&<details><summary>Модули и связанные репозитории</summary>
     <label>По одному модулю на строку<textarea data-field="buildModules" rows={5} maxLength={4096} placeholder={"core org.example.core\nweb org.example.web core"}
       value={String(settings.buildModules??"")} onChange={event=>change("buildModules",event.target.value)}/></label>
     <small>Укажите имя, Java-пакет и имена зависимостей через пробел. Для отдельного репозитория вместо пакета укажите ID проекта команды, версию паспорта и SHA коммита через двоеточие. Каждый пакет должен содержать код и тесты. Пустое поле оставляет только общую проверку. Перед PR весь основной проект проверяется целиком.</small>
   </details>}
   <label>Лимит запроса, байт UTF-8<select data-field="inputBytes" value={String(settings.inputBytes??defaults.inputBytes)} onChange={e=>change("inputBytes",e.target.value)}>
    {choices("inputBytes",[32000,64000,120000,180000,240000]).map(n=><option key={n} value={n}>{n.toLocaleString("ru-RU")}</option>)}
   </select></label>
   <small>При превышении лимита вызов остановится. Обязательные данные сохранятся.</small>
   <label>Ответ на ревью или консультацию, токенов<select data-field="reviewTokens" value={String(settings.reviewTokens??defaults.reviewTokens)} onChange={e=>change("reviewTokens",e.target.value)}>
    {choices("reviewTokens",[512,1024,2048,4096,8192]).map(n=><option key={n}>{n}</option>)}
   </select></label>
   <label>Адресное ревью<select data-field="targetedReview" value={String(settings.targetedReview??defaults.targetedReview)} onChange={e=>change("targetedReview",e.target.value)}>
    <option value="true">По связям и замечаниям</option><option value="false">Все правки команды</option>
   </select></label>
   {mode==="COMPACT"&&settings.targetedReview!=="false"&&<small>При локальной правке проверяются изменённые пункты и их связи. В объектном режиме заключения по независимым пунктам сохраняются при совпадении условий. Для незатронутых ролей возможно повторное использование чистого заключения при включённом подтверждении.</small>}
   <label>Подтверждение исправлений<select data-field="verifyChanges" value={String(settings.verifyChanges??defaults.verifyChanges)} onChange={e=>change("verifyChanges",e.target.value)}>
    <option value="true">Требовать от автора замечания</option><option value="false">Обычное повторное ревью</option>
   </select></label>
   <small>Обязательные роли и согласования остаются. {live?"Настройки применятся со следующего вызова в этом запуске.":project?"Настройки действуют с нового запуска проекта.":"Настройки действуют с новой публикации."}</small>
  </>}
 </fieldset>;
}

export function StoryContextPanel({detail,usage=false}:{detail:Detail;usage?:boolean}){
 const s={...contextSummary(detail.work),...(detail.passport?{policy:detail.passport.policy}:{})};
 if(!s.policy||s.policy.contextMode==="LEGACY")return null;
 const costs=stageCosts(detail.work,detail.passport?.usage??[],Object.keys(artifactNames));
 const journal=inferenceReport(detail.passport?.usage??[]);
 const report=objectCosts(detail.passport?.usage??[],detail.artifacts,detail.work);
 type ProofTable={inputs:{stage:string;digest:string;nodes:number;files:number}[];sameSnapshot:boolean;commit?:string;browserCases?:number;handoffs:number;scenarios?:number;unlinked?:number;missingStages:string[];scope:string};
 const proofs=uniqueWork(detail.work).flatMap(w=>{
  const meta=w.result._sdd as {artifactType?:string;inference?:{context?:{evidenceReport?:ProofTable}}}|undefined;
  const report=meta?.inference?.context?.evidenceReport;
  return w.state==="COMPLETE"&&meta?.artifactType&&report?[{report,stage:meta.artifactType,id:w.taskId}]:[];
 });
 const generated=uniqueWork(detail.work).flatMap(w=>{
  const meta=w.result._sdd as {artifactType?:string;inference?:{modelCalled?:boolean;mode?:string;generatedChecks?:string[];developerTests?:number;context?:{compiledTests?:number}}}|undefined;
  const receipt=meta?.inference;
  const count=receipt?.generatedChecks?.length??receipt?.context?.compiledTests??0;
  if(w.state!=="COMPLETE"||!meta?.artifactType||!count)return [];
  return [{stage:meta.artifactType,task:w.taskId,count,modelSkipped:receipt?.modelCalled===false,developerTests:receipt?.developerTests??0}];
 });
 const routes=uniqueWork(detail.work).flatMap(w=>{
  const m=w.result._sdd as {artifactType?:string;role?:string;riskSlot?:string;reviewRoute?:string;reviewReason?:string;impact?:{review:number;retained:number;changed:number};modelCalled?:boolean;inference?:{context?:{route?:string;toolLimit?:number}}}|undefined;
  if(w.state!=="COMPLETE"||w.operation!=="collective.review"||!m?.artifactType||!m.role)return [];
  const rules=m.reviewRoute==="RULES"&&m.modelCalled===false;
  return [{task:w.taskId,stage:m.artifactType,role:m.role,slot:m.riskSlot,rules,review:m.reviewRoute,reason:m.reviewReason,impact:m.impact,transport:m.inference?.context?.route,toolLimit:m.inference?.context?.toolLimit}];
 });
 function downloadCosts(){
  const url=URL.createObjectURL(new Blob([JSON.stringify({schemaVersion:4,quality:qualitySamples(detail),proofs,commit:detail.passport?.currentCommit,stages:costs,objectCosts:report,journal,reviewReasons,routes,generated,graphExchange:s.graphExchange},null,2)],{type:"application/json"}));
  const link=document.createElement("a");
  link.href=url;link.download="sdlc-costs.json";link.click();
  setTimeout(()=>URL.revokeObjectURL(url),1000);
 }
 const totalsByStage=budgetTotals(detail.passport?.usage??[]);
 const extra=s.calls.reduce((sum,c)=>sum+(c.expansionBytes?1:0)+(c.partCalls??0),0);
 const measured=s.calls.filter(c=>c.boardBytes!==undefined);
 const totals=measured.reduce((sum,c)=>({before:sum.before+c.originalBytes,after:sum.after+c.requestBytes+(c.expansionBytes??0)+(c.partBytes??0),board:sum.board+(c.boardBytes??0)}),{before:0,after:0,board:0});
 const n=(v:number)=>v.toLocaleString("ru-RU");
 const compared=s.calls.filter(c=>c.candidateBytes!==undefined&&c.baselineBytes!==undefined);
 const base=compared.reduce((sum,c)=>sum+c.baselineBytes!,0),candidate=compared.reduce((sum,c)=>sum+c.candidateBytes!,0);
 const parts:Record<string,string>={acceptedDependencies:"Принятые документы",system:"Инструкции и навыки",artifact:"Текущая редакция",previousArtifact:"Предыдущая редакция",knowledgeCandidates:"База знаний",originalStory:"История",conversation:"Обсуждение",sharedStory:"Общие решения",executionEvidence:"Результаты проверок",protectedHumanContent:"Защищённые правки",workOrder:"Задание"};
 const peak=Math.max(1,...report.stages.map(r=>r.tokens));
 const reasons:Record<string,string>={SCOPE:"Изменилась редакция, условия адресной проверки не выполнены",POLICY:"Изменился порядок ревью",DEPENDENCIES:"Изменились зависимости или их версии",DISCUSSION:"Изменилось обсуждение",EVIDENCE:"Изменились результаты проверок",MODEL:"Изменилась модель или адаптер",ROLE:"Изменился паспорт роли",KNOWLEDGE:"Сменился пакет знаний",MEMORY:"Изменились общие решения или условия работы с памятью",FINDINGS:"Прошлое заключение не подходит для переноса после форматирования",GLOBAL:"Изменения затронули весь документ",NO_INDEPENDENT:"Не подтверждено независимое заключение по неизменным объектам",OBJECT_DELTA:"Проверка затронутых объектов",FIRST:"Первая проверка роли на этапе",DISABLED:"Повторное использование выключено",CHANGED:"Изменился документ. Нет применимого заключения",CONTEXT:"Не совпали условия проверки или обсуждение"};
 const reviewReasons:Record<string,number>={};
 for(const c of s.calls)if(c.reason){
  const label=reasons[c.reason]??"Причина не определена";
  reviewReasons[label]=(reviewReasons[label]??0)+1;
 }
 return <details className="story-board" open={!usage}>
  <summary>Общая память · {s.policy.contextMode==="FULL"?"полная":s.policy.strategy==="OBJECT"?"Объектная сборка":s.policy.strategy==="GRAPH"?"по связям":s.policy.strategy==="SHADOW"?"сравнение":"по ролям"} · вызовов шлюза {journal.calls} · без консультаций · повторно использовано заключений {s.reused}
    {s.original>0&&<> · объём запросов завершённых заданий {s.bytes>s.original?"+":""}{(100*(s.bytes-s.original)/s.original).toFixed(1)}%</>}</summary>
  {!!s.continuity.length&&<details open><summary>Продолжение сессий · заданий {s.continuity.length}</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап и роль</th><th>Новые</th><th>Продолжены</th><th>Смена по расходу</th><th>По черновику</th><th>Повторные страницы</th><th>Пропущено инструкций</th></tr></thead>
    <tbody>{[...s.continuity].reverse().map(row=><tr key={row.task}>
     <td>{artifactNames[row.type]??row.type}<small>{roles[row.role]??row.role}</small></td>
     <td>{row.fresh}</td><td>{row.resumed}</td><td>{row.compact}</td><td>{row.fallback}</td>
     <td>{row.pages} · {n(row.pageBytes)} Б</td><td>{n(row.instructionBytes)} Б</td>
    </tr>)}</tbody></table></div>
   <small>Завершённые задания автора с данными адаптера. Указан объём текста, заменённого ссылками. Фактические токены видны в разделе «Расход токенов».</small>
  </details>}
  {!!s.library.length&&<details open><summary>Общий контекст продукта · заданий {s.library.length}</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап и роль</th><th>Снимок</th><th>Доступны по запросу</th><th>Получены через MCP</th></tr></thead>
    <tbody>{[...s.library].reverse().map(row=><tr key={row.task}>
     <td>{artifactNames[row.type]??row.type}<small>{roles[row.role]??row.role}</small></td>
     <td><code title={row.snapshot}>{row.snapshot.slice(0,12)}</code></td>
     <td>{row.available.length?<details><summary>Этапов · {row.available.length}</summary>
      {row.available.map(key=><div key={key}>{artifactNames[key]??key}</div>)}</details>:"Только задание"}</td>
     <td>{row.delivered.length?row.delivered.map(key=><div key={key}>{artifactNames[key]??key}</div>):"Без дополнительных чтений"}</td>
    </tr>)}</tbody>
   </table></div>
   <small>Одинаковый снимок означает один набор принятых редакций. Диалоги ролей разделены. В последней колонке указаны этапы, из которых MCP вернул хотя бы один фрагмент. Данные в исходном задании и просмотр каталога сюда не входят.</small>
  </details>}
  {!!s.calls.length&&<details><summary>Обмен объектами по этапам · заданий {s.calls.length}</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>Роль</th><th>По полям</th><th>Строк на входе G/1</th><th>Команд G/1 от агента</th><th>Сокращение, Б</th><th>Чтения MCP</th><th>Изменения</th></tr></thead>
    <tbody>{[...s.calls].reverse().map(c=><tr key={c.task}><td>{artifactNames[c.type]??c.type}</td><td>{roles[c.role]??c.role}</td>
     <td>{c.formalCount==null?"—":c.formalCount+" из "+(c.nodeCount??"—")}</td><td>{c.graphRows??"—"}</td><td>{c.graphOperations??"—"}{!!c.graphUpdates&&<small> · правок по полям и связям {c.graphUpdates}</small>}</td><td>{c.graphSavedBytes?n(c.graphSavedBytes):"—"}</td><td>{c.mcpCalls??"—"}</td><td>{c.changeCount??"—"}</td></tr>)}</tbody>
   </table></div><small>Показаны завершённые задания. G/1 объединяет названия полей в заголовок таблицы. Сокращение измерено в байтах запроса до отправки, без учёта ответов и кеша. Прочерк означает отсутствие замера. Адреса и правки доступны ниже в деталях задания.</small>
  </details>}
  {!!proofs.length&&<details><summary>Фактическая часть отчётов · {proofs.length}</summary>
    {proofs.map(({stage,id,report:r})=><details key={id}><summary>{artifactNames[stage]??stage} · {r.sameSnapshot?r.commit?.slice(0,12):"Нет единого подтверждения SHA"}</summary>
      <p>{r.scope}. Передано замечаний {r.handoffs}. Подтверждённых браузерных случаев {r.browserCases??"—"}.</p>
      {!!r.missingStages.length&&<p>Нет входных редакций · {r.missingStages.map(s=>artifactNames[s]??s).join(", ")}</p>}
      {!!r.scenarios&&<p>Сценариев {r.scenarios} · без связанного теста {r.unlinked}. Связь не подтверждает прогон.</p>}
      <table><thead><tr><th>Источник</th><th>Узлы</th><th>Файлы</th><th>Хеш данных</th></tr></thead><tbody>
      {r.inputs.map(i=><tr key={i.stage}><td>{artifactNames[i.stage]??i.stage}</td><td>{i.nodes}</td><td>{i.files}</td><td title={i.digest}>{i.digest.slice(0,12)}</td></tr>)}</tbody></table>
    </details>)}</details>}
  {!!generated.length&&<details><summary>Проверки, созданные по правилам · {generated.reduce((n,r)=>n+r.count,0)}</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>Создано</th><th>Из разработки</th><th>Подготовка</th></tr></thead>
    <tbody>{generated.map(r=><tr key={r.task}><td>{artifactNames[r.stage]??r.stage}</td><td>{r.count}</td><td>{r.developerTests}</td><td>{r.modelSkipped?"Без вызова модели":"Совместно с агентом"}</td></tr>)}</tbody>
   </table></div><small>Показана генерация тестов. Результат выполнения должен подтвердить Sandbox.</small>
  </details>}
  {!!routes.length&&<details><summary>Кто проверял · без вызова модели по правилам {routes.filter(r=>r.rules).length} из {routes.length}</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>Проверка</th></tr></thead><tbody>
    {routes.map(r=><tr key={r.task}><td>{artifactNames[r.stage]??r.stage}</td><td>{r.rules?"Связи и коммит PR в протоколе Sandbox":(roles[r.role]??r.role)}
    <small>{r.review==="EXACT"?"Проверено автоматически":r.review==="DELTA"?"Изменения и зависимости":r.reason?reasons[r.reason]??r.reason:""} {r.transport} {r.toolLimit?" · лимит MCP "+r.toolLimit:""}</small>
    {r.impact&&<small>Изменено {r.impact.changed} · на проверке {r.impact.review} · сохранено {r.impact.retained}</small>}
    {r.slot&&<small> · выбор по изменениям, исходная роль — {roles[r.slot]??r.slot}</small>}</td></tr>)}
   </tbody></table></div>
  </details>}
  <InferenceReport report={journal} reasons={reviewReasons}/>
  <details><summary>Ревью по объектам и проверки из OpenAPI</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>В области ревью</th><th>Перенесено объектов</th><th>Проверок автором</th><th>Пропущено вызовов независимых ролей</th><th>Проверок из OpenAPI</th></tr></thead>
    <tbody>{report.stages.map(r=><tr key={r.stage}><td>{artifactNames[r.stage]??r.stage}</td>
     <td>{r.freshObjects||"—"}</td><td>{r.retained}</td><td>{r.authorReviews}</td><td>{r.independent}</td><td>{r.generated}</td></tr>)}</tbody>
   </table></div><small>Показаны зарегистрированные результаты. Объекты учитываются по каждой роли и редакции. Проверки из OpenAPI входят в план и требуют выполнения. Для старых заданий детализация может отсутствовать.</small>
  </details>
  <details open><summary>Стоимость принятого артефакта · токены</summary>
   <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>Вызовы шлюза</th><th>Без замера</th><th>Токены</th><th>Принято</th><th>На артефакт</th><th>Сохранено заключений по объектам</th></tr></thead>
    <tbody>{report.stages.map(r=><tr key={r.stage}><td>{artifactNames[r.stage]??r.stage}</td><td>{r.calls}</td><td>{r.missing}</td>
     <td>{r.calls>r.missing?n(r.tokens):"—"}{r.tokens>0&&<div className="token-bar" style={{width:100*r.tokens/peak+"%"}}/>}</td><td>{r.accepted}</td><td>{!r.accepted?"В работе":r.perAccepted==null?"—":(r.missing||r.legacyCalls?"≥ ":"")+n(Math.round(r.perAccepted))}</td><td>{r.retained}</td></tr>)}</tbody>
   </table></div>
   <small>Токены всех измеренных вызовов этапа, включая доработки и отклонённые ответы, делятся на число принятых редакций. При неполных данных показана нижняя граница. Консультации отдельно · {report.consultations.calls}.</small>
  </details>
  <details><summary>Расход по версиям настроек памяти</summary>
   {report.versions.map(v=><section key={String(v.epoch)+v.strategy}>
    <h4>{v.epoch?v.strategy+" · "+(epochLabel(v.epoch)):"До обновления · версия неизвестна"}</h4>
    <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>Вызовы шлюза</th><th>Без ответа шлюза</th><th>Запросы, Б</th><th>MCP · вызовы / Б</th><th>Токены с замерами</th></tr></thead>
     <tbody>{v.stages.map(r=><tr key={r.stage}><td>{artifactNames[r.stage]??r.stage}</td><td>{r.calls}</td><td>{v.epoch?r.unconfirmed:"—"}</td>
      <td>{v.epoch?n(r.requestBytes):"—"}</td><td>{v.epoch?r.mcpCalls+" / "+n(r.mcpBytes):"—"}</td><td>{r.calls>r.missing?n(r.tokens):"—"}</td></tr>)}</tbody>
    </table></div>
   </section>)}
   <button type="button" onClick={downloadCosts}>Скачать замеры по версиям</button>
   <CostComparison current={costs} names={artifactNames} samples={qualitySamples(detail)}/>
  </details>
  {s.policy.operationBudget&&<p>Лимит на задание со всеми попытками · {n(Number(s.policy.operationBudget))} токенов</p>}
  {(s.policy.stageBudget||s.policy.storyBudget)&&<section>
   <h4>Бюджет запуска · {n(totalsByStage.total)} из {s.policy.storyBudget?n(Number(s.policy.storyBudget)):"∞"} токенов</h4>
   {totalsByStage.unknown>0&&<p>Вызовов без полных показаний · {totalsByStage.unknown}</p>}
   {s.policy.stageBudget&&totalsByStage.stages.map(([stage,value])=><p key={stage}>{artifactNames[stage]??stage} · {n(value)} из {n(Number(s.policy!.stageBudget))}</p>)}
  </section>}
  {extra>0&&<p>В завершённых заданиях с данными контекста · {s.calls.length} первичных вызовов и {extra} дополнительных. Парное сравнение учитывает только первичные запросы.</p>}
  <p>Текущая стратегия · {s.policy.adaptive==="true"?"адаптивная · ":""}{s.policy.contextMode==="FULL"?"Полный контекст":s.policy.strategy==="OBJECT"?"Объектная сборка":s.policy.strategy==="GRAPH"?"Граф зависимостей":s.policy.strategy==="SHADOW"?"Сравнение с графом":"По роли"}</p>
  {!usage&&<details><summary>Сравнение по этапам · с парными замерами {costs.filter(r=>r.paired).length} из {costs.length}</summary>
   <p>Размеры в байтах сравниваются для одних и тех же заданий. Отправленный объём включает дозапросы и сборку частей. Токены и вызовы учитывают все доступные показания шлюза по этапу.</p>
   <div className="passport-scroll"><table><thead><tr><th>Этап</th><th>Пар</th><th>По роли</th><th>По графу</th><th>Отправлено</th><th>Вызовы</th><th>Повторы без модели</th><th>Токены</th></tr></thead>
    <tbody>{costs.map(r=><tr key={r.stage}><td>{artifactNames[r.stage]}</td><td>{r.paired}</td>
     <td>{r.paired?n(r.roleBytes):"—"}</td><td>{r.paired?n(r.graphBytes):"—"}</td><td>{r.paired?n(r.sentBytes):"—"}</td>
     <td>{r.calls}</td><td>{r.reused}</td><td>{r.unknown?"Неполные данные":r.calls?n(r.tokens):"—"}</td>
    </tr>)}</tbody></table></div>
   <button type="button" onClick={downloadCosts}>Скачать замеры без текстов документов</button>
  </details>}
  {s.policy.fullStages&&<p>Всегда полный контекст · {s.policy.fullStages.split(",").map(k=>artifactNames[k]??k).join(", ")}</p>}
  {base>0&&<p className="notice">Сравнение на одних и тех же данных · вызовов {compared.length}<br/>По роли {n(base)} Б · по графу {n(candidate)} Б · разница {((candidate/base-1)*100).toFixed(1)}%. Выбран граф в {compared.filter(c=>c.graphApplied).length} случаях. Сравнение выполняется локально. Сборка частей и дозапросы учитываются отдельно.</p>}
  <p>{detail.artifacts.length} редакций · повторно использовано заключений {s.reused}</p>
  {s.reused===0&&s.calls.length>0&&<p>Готовых заключений без нового вызова не применялось. Для повторного использования проверяются редакция, роль, зависимости, обсуждение и настройки модели. Для локальных правок учитываются роли, связи пунктов и результаты предыдущей проверки.</p>}
  {measured.length>0&&<p><strong>С детализацией памяти · {measured.length} из {s.calls.length} заданий</strong><br/>
    До обработки {n(totals.before)} Б → после {n(totals.after)} Б. Из них общие данные истории занимают {n(totals.board)} Б до экранирования JSON.</p>}
  {s.carried.length>0&&<details><summary>Повторно применены заключения · {s.carried.length}</summary>
   {s.carried.map(c=><p key={c.task}>{roles[c.role]??c.role} · {c.changes.includes("JSON_LAYOUT")?"изменилось только форматирование JSON":"правки в независимых пунктах · "+c.changes.join(", ")}</p>)}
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
  {s.policy.mcpReads&&<p><b>Объектная память MCP</b> · обращений {s.calls.reduce((sum,c)=>sum+(c.mcpCalls??0),0)} · получено {n(s.calls.reduce((sum,c)=>sum+(c.mcpBytes??0),0))} Б. Ответы инструментов учитываются отдельно от исходного запроса.</p>}
  {s.original>0&&<p><strong>{s.bytes===s.original?"Объём запросов не изменился":(s.bytes>s.original?"Запросы выросли на ":"Запросы сократились на ")+n(Math.abs(s.bytes-s.original))+" Б ("+(100*Math.abs(s.bytes-s.original)/s.original).toFixed(1)+"%)"}</strong> · Сравнение размеров перед отправкой, без учёта кеша модели.</p>}
  <p>Запросы до обработки {n(s.original)} Б, после {n(s.bytes)} Б. Узлов в виде индекса {s.indexed}. Учтены успешные задания агентов без консультаций.</p>
  <small>Лимит запроса {s.policy.inputBytes??defaults.inputBytes} Б · ответ рецензента до {s.policy.reviewTokens??defaults.reviewTokens} токенов. Размеры запросов измерены в байтах.</small>
  {s.calls.slice().reverse().map(c=><details key={c.task}>
    <summary>{artifactNames[c.type]??c.type} · {roles[c.role]??c.role} · {n(c.requestBytes)} Б {c.checks.length>0&&"· проверок "+c.checks.length}</summary>
    <p>{c.mode==="FULL"?"Полный":"Компактный"} · снимок {c.storyRevision.slice(0,12)} · исходный запрос {n(c.originalBytes)} Б · лимит ответа {c.outputBudget} токенов</p>
    <p>Пунктов в индексе · {c.indexedNodes} · решений из принятых этапов · {c.inheritedDecisions??0}{c.boardBytes!==undefined&&<> · общие данные {n(c.boardBytes)} Б</>}</p>
    {c.productSnapshot&&c.productStages?.length?<details open>
     <summary>Общий контекст продукта · {c.productStages.length} этапов · {c.productSnapshot.slice(0,12)}</summary>
     <p>{c.productAccess==="INLINE_ONLY"?"В запросе не хватило места для подключения каталога. Переданы данные задания.":"Доступны для чтения принятые редакции. У каждой роли свой диалог."}</p>
     <p>{c.productStages.map(key=>artifactNames[key]??key).join(" · ")}</p>
     <small>Из кеша оркестратора при последнем обращении · {c.productCacheHits??0} из {c.productStages.length}. Это доступные материалы. Фактические запросы указаны в журнале чтений MCP.</small>
    </details>:null}
    {(c.modelPin||c.readRefs?.length||c.productRefs?.length)?<details open={!!c.modelPin}><summary>Обмен объектами {c.modelPin==="launch"?"· модель запуска":c.modelPin?"· модель v"+c.modelPin.split(":")[0]:"· MCP"}</summary>
     {c.formalCount!=null&&<p>С формальными полями · {c.formalCount} из {c.nodeCount}</p>}
     {([["Поля в запросе",c.inlineRefs],["Адреса объектов",c.indexRefs],["Карточки модели",c.productRefs],["Чтения MCP",c.readRefs],["Изменения",c.modelChanges]] as const).map(([label,ids])=>!!ids?.length&&<details key={label}><summary>{label} · {ids.length}</summary><ul>{ids.map(id=><li key={id}>{id}</li>)}</ul></details>)}
     {(c.refsTruncated||(c.changeCount??0)>120)&&<small>Показана часть журнала.</small>}
    </details>:null}
    {c.objectCount!==undefined&&<p>Объекты команды · с полным текстом {c.objectCount-c.indexedNodes} из {c.objectCount}</p>}
    {!!c.partCount&&<p>Собрано частей · {c.partCount} · из сохранённой работы {c.resumedParts??0} · дополнительных вызовов {c.partCalls} · {n(c.partBytes??0)} Б</p>}
    {c.delta&&<p>{c.delta.includes("DOCUMENT")?"Проверяется весь документ после изменения структуры, общих полей или файлов.":`Изменено пунктов · ${c.delta.length}. Осталось в индексе текущего документа · ${c.indexedLocal?.length??0}.`}</p>}
    {c.mcpObjects!==undefined&&<p>MCP · доступно объектов {c.mcpObjects} · обращений {c.mcpCalls} · ответов {n(c.mcpBytes??0)} Б</p>}
    {c.expansionBytes&&<p>Дополнительный вызов · {n(c.expansionBytes)} Б · {c.expandedIds?.join(", ")}</p>}
    {c.estimateExceeded&&<p className="notice">Оценка входа выше выбранного порога. Фактический расход см. в разделе «Расход токенов».</p>}
    {c.reason&&<p>{reasons[c.reason]??c.reason}</p>}
    {c.route&&<p>Маршрут · {c.route} · производных файлов {c.derivedCount??0} · заранее передано объектов {c.prefetched??0} · исправлений через модель {c.repairCalls??0}
     {c.inlineBytes!=null&&<> · без MCP {n(c.inlineBytes)} Б</>}</p>}
    {c.baselineBytes!==undefined&&<p>По роли {n(c.baselineBytes)} Б · по графу {n(c.candidateBytes!)} Б · отправлено {c.route??(c.graphApplied?"по графу":"по роли")}</p>}
    {c.parts&&<details><summary>Состав запроса до экранирования · оценка входа {n(c.estimatedTokens??0)} токенов</summary>
     {Object.entries(c.parts).sort((a,b)=>b[1]-a[1]).map(([k,v])=><p key={k}>{parts[k]??k} · {n(v)} Б</p>)}</details>}
    {c.checks.map(v=><p key={v.id}><strong>{v.target} · {v.status==="VERIFIED"?"Подтверждено":"Открыто"}</strong> — {v.reason}</p>)}
  </details>)}
 </details>;
}
