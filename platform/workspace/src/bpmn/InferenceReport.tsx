import {costGroups,epochLabel} from "./story-context";
import {useState} from "react";
import {measuredTraffic,type inferenceReport} from "./story-context";
import {artifactNames,roles,opLabel} from "./RuntimeRoute";
const number=(n?:number|null)=>n==null?"—":Math.round(n).toLocaleString("ru-RU");
const sections:Record<string,string>={savedObjects:"Сохранённые объекты",workSession:"Остаток работы",objectTask:"Цели",providedUnitTests:"Покрытие разработчика",compiledTests:"Сгенерированные тесты",teamPractice:"Практики команды",skillIds:"Навыки",acceptedDependencies:"Зависимости",workOrder:"Задание",executionEvidence:"Результаты проверок",project:"Проект",originalStory:"Исходная задача",sharedStory:"Общая память",knowledgeCandidates:"Знания",productModel:"Модель продукта",artifact:"Документ",previousArtifact:"Предыдущая редакция",reviewRemarks:"Замечания",conversation:"Обсуждение",continuePiece:"Фрагмент",missingRequired:"Обязательные поля",protectedHumanContent:"Решения человека",patchTemplate:"Формат изменений",other:"Прочее"};
const operation=(s:string)=>s==="artifact.part"?"Сборка документа":s==="context.expand"?"Дозапрос":opLabel(s);
const time=(s:string)=>new Date(s).toLocaleString("ru-RU");
export const why:Record<string,string>={INITIAL:"Первый вызов",PART:"Следующая порция",FORMAT:"Исправление формата",EXPAND:"Дозапрос контекста",CONSULT:"Консультация",AUTO_RETRY:"Автоповтор",OPERATOR_RETRY:"Повтор оператором",UNATTRIBUTED:"Причина повтора не зафиксирована"};
type Report=ReturnType<typeof inferenceReport>;
const modelLabel=(name?:string|null)=>name?.startsWith("profile-")?"Профиль "+name.slice(8,20):name??"Модель неизвестна";
function sample(s:Report["comparisons"][number]["before"]){
 return <>{number(s.tokens/s.calls)} · {s.calls} выз.<small>{s.strategy} · {epochLabel(s.epoch)} · {s.traced?"с детализацией MCP":"без детализации MCP"}</small></>;
}
export function InferenceReport({report:r,reasons}:{report:Report;reasons:Record<string,number>}){
 const [stage,setStage]=useState("");
 const rows=r.rows.filter(x=>!stage||x.stage===stage);
 const t=measuredTraffic(rows);
 const repeats=costGroups(rows,true);
 const pairs=r.comparisons.filter(x=>!stage||x.after.stage===stage);
 return <>
  <div className="inference-stats">
   <div>Токены по замерам<strong>{r.measured?number(r.tokens):"—"}</strong>Измерено {r.measured} из {r.calls} вызовов</div>
   <div>Повторные чтения<strong>{r.covered?r.repeats+" из "+r.reads:"—"}</strong>Пропущено {r.covered?number(r.omittedBytes)+" Б текста":"—"}</div>
   <div>Из прошлых вызовов<strong>{r.covered?r.earlierPages:"—"}</strong>Повторно отправлено страниц</div>
   <div>Пакетные чтения<strong>{r.covered?r.batches:"—"}</strong>Записей в черновик · {r.covered?r.writes:"—"}</div>
  </div>
  <details><summary>Расход по профилям и ролям · заданий с несколькими вызовами {repeats.length}</summary>
   {repeats.map(g=><div key={g.key}><strong>{artifactNames[g.first.stage]??g.first.stage} · {roles[g.first.role]??g.first.role} · {g.calls} выз.</strong>
    <ul>{g.items.map((x,i)=><li key={i}>{why[x.dispatchReason??""]??operation(x.operation)} {x.previousFailure&&<code>{x.previousFailure}</code>} · {modelLabel(x.model)} · {x.startedAt?time(x.startedAt):"—"} · {number(x.requestBytes)} Б · {x.input==null||x.output==null||x.unconfirmed?"Без замера":number(x.input+x.output)+" токенов"}</li>)}</ul></div>)}
   {!!repeats.length&&<p>Один номер задания может включать исправление ответа или повтор после сбоя. Содержимое запросов здесь не сравнивается.</p>}
   <div className="passport-scroll inference-log"><table><thead><tr><th>Этап и роль</th><th>Операция и профиль</th><th>Замеры / вызовы</th><th>Токены</th><th>За вызов</th><th>Новый вход</th><th>Кеш</th><th>MCP</th></tr></thead>
    <tbody>{costGroups(rows).map(g=><tr key={g.key}><td>{artifactNames[g.first.stage]??g.first.stage}<small>{roles[g.first.role]??g.first.role}</small></td>
     <td>{operation(g.first.operation)}<small>{modelLabel(g.first.model)} · {g.first.strategy??"—"}</small></td>
     <td>{g.measured} / {g.calls}</td><td>{number(g.measured?g.tokens:null)}</td><td>{number(g.average)}</td>
     <td>{number(g.split?g.fresh:null)}</td><td>{number(g.split?g.cached:null)}</td><td>{number(g.mcp)}</td></tr>)}</tbody></table></div>
   <p>Среднее по измеренным вызовам. Состав заданий у профилей может различаться.</p>
  </details>
  <p>По выбранным этапам · новый вход {t.split?number(t.fresh):"—"} · кеш {t.split?number(t.cached):"—"} (разбивка {t.split} из {t.calls}) · выход {t.generated?number(t.output):"—"} ({t.generated} из {t.calls})</p>
  <p>Вызовы шлюза {t.calls}, из них исправление формата {t.repairs}. Зафиксировано обращений MCP {t.mcp}. Внутренние шаги модели шлюз не сообщает.</p>
  <small>Без консультаций. Детализация MCP есть для {r.covered} из {r.calls} вызовов. Повторы считаются по страницам объектов внутри одного вызова, включая уже переданные поля задания. Между вызовами считаются совпадения отправленных страниц по версии, содержимому и позиции. Новая сессия может нуждаться в том же тексте. Вход включает кеш.</small>
  <details><summary>Изменение расхода и журнал вызовов</summary>
   <label>Этап <select value={stage} onChange={e=>setStage(e.target.value)}><option value="">Все этапы</option>
    {[...new Set(r.rows.map(x=>x.stage))].map(s=><option key={s} value={s}>{artifactNames[s]??s}</option>)}</select></label>
   <h4>Среднее число токенов на измеренный вызов</h4>
   {pairs.length?<div className="passport-scroll"><table><thead><tr><th>Этап и операция</th><th>Раньше</th><th>Позже</th><th>Изменение</th></tr></thead>
    <tbody>{pairs.map(({before,after,change},i)=><tr key={i}><td>{artifactNames[after.stage]??after.stage} · {roles[after.role]??after.role}
     <small>{operation(after.operation)} · {modelLabel(after.model)} · {after.taskKey?"задание "+after.taskKey.slice(0,8):"без ID задания"}</small></td><td>{sample(before)}</td><td>{sample(after)}</td>
     <td>{change==null?"—":(change>0?"+":"")+change.toFixed(1)+"%"}</td></tr>)}</tbody></table></div>
    :<p>Пока нет двух серий замеров для одной операции, роли, модели и этапа с известными настройками.</p>}
   <small>Профиль обозначает конфигурацию шлюза, точная модель неизвестна. Серии разделены по версии настроек, стратегии и наличию детализации MCP. По одному заданию сравниваются измеренные вызовы. Для старых записей без ID доступно только сравнение по операции. Сравнение не требует повторной генерации.</small>
   <h4>Вызовы шлюза · от новых к старым</h4>
   <div className="passport-scroll inference-log"><table><thead><tr><th>Этап и время</th><th>Операция</th><th>Вход</th><th>Новый вход</th><th>Из кеша</th><th>Выход</th><th>Всего</th><th>MCP</th><th>Повторы / чтения</th><th>Из прошлых вызовов</th><th>Пакеты</th><th>Пропущено, Б</th></tr></thead>
    <tbody>{rows.slice().reverse().map((x,i)=><tr key={i}><td>{artifactNames[x.stage]??x.stage}<small>{x.startedAt?time(x.startedAt):"—"}</small></td>
     <td>{operation(x.operation)}<small>{why[x.dispatchReason??""]??"Причина не записана"} {x.previousFailure}</small>
     {x.packet&&<details><summary>{x.packet.batch?"Порция "+x.packet.batch:"Состав запроса"} · {number(x.requestBytes)} Б</summary>
      <p>Инструкции {number(x.packet.systemBytes)} Б · данные {number(x.packet.userBytes)} Б · ответы MCP {number(x.mcpBytes)} Б</p>
      {x.packet.unlinked>=0&&<p>Сохранено объектов и файлов {x.packet.saved} · без прямых связей {x.packet.unlinked} · выбрано {x.packet.focus}</p>}
      {x.packet.replyDelivery&&<p>Запись порций через проверенный ответ · MCP только для чтения</p>}
      {!!x.packet.planned&&<p>Запланировано строк {x.packet.planned} · осталось {x.packet.outstanding}</p>}
      {!!x.packet.excluded&&<p>Входы только для уже проверенных объектов исключены · {x.packet.excluded}</p>}
      <table><tbody>{Object.entries(x.packet.fields).sort((a,b)=>b[1]-a[1]).map(([key,value])=><tr key={key}><td>{sections[key]??"Прочее"}</td><td>{number(value)} Б</td></tr>)}</tbody></table>
      <small>Размеры полей до экранирования. Токены измеряются за вызов целиком.</small>
     </details>}<small>{roles[x.role]??x.role} · {modelLabel(x.model)} · {x.strategy??"—"}</small></td>
     <td>{number(x.input)}</td><td>{number(x.input==null||x.cached==null?null:x.input-x.cached)}</td><td>{number(x.cached)}</td><td>{number(x.output)}</td>
     <td>{x.unconfirmed?"Нет ответа":x.input==null||x.output==null?"Без замера":number(x.input+x.output)}</td>
     <td>{x.trace||x.epoch&&!x.unconfirmed?number(x.mcpCalls):"—"}</td><td>{x.trace?x.trace.repeats+" / "+x.trace.reads:"—"}</td>
     <td>{number(x.trace?.earlierPages)}
       {!!x.trace?.earlierPages&&<details><summary>Повторные страницы</summary>
        <p>Передано повторно {number(x.trace.earlierBytes)} Б · без размера {number(x.trace.unknownPageSizes??x.trace.earlierPages)}</p>
        {Object.entries(x.trace.pageKinds??{}).map(([k,v])=><div key={k}>{({REQUIRED:"Обязательные замечания",CONTINUATION:"Продолжение",FILE:"Файл",RULES:"Знания и правила",INPUT:"Задание",DRAFT:"Черновик",OBJECT:"Связанный объект"} as Record<string,string>)[k]??"Прочее"} · {v}</div>)}
        <small>Размер текста страниц без обёртки. Совпадение не доказывает лишнее чтение.</small></details>}</td><td>{number(x.trace?.batches)}</td><td>{number(x.trace?.omittedBytes)}</td></tr>)}</tbody></table></div>
   <small>Codex сообщает токены за весь вызов. Внутренние шаги MCP отдельно в токенах не измеряются.</small>
  </details>
  <details><summary>Почему потребовалось новое ревью · все этапы</summary>
   {Object.keys(reasons).length?Object.entries(reasons).map(([reason,n])=><p key={reason}>{reason} · <strong>{n}</strong></p>):<p>Нет завершённых ревью с указанием причины.</p>}
  </details>
 </>;
}
