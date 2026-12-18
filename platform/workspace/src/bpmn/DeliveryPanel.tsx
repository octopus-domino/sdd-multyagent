import {benchmark,targets} from "./run-benchmark";
import {projectGraph} from "./project-graph";
import {useState} from "react";
import {coverage,meta,problems,routes} from "./delivery";
import {artifactNames,roles,opLabel} from "./RuntimeRoute";
import {why} from "./InferenceReport";
import type {Detail} from "./runtime-api";
import "./delivery.css";

const modes:Record<string,string>={QUALITY_REPORT:"Отчёт по выполненным проверкам",SPRING_API:"REST и DTO из OpenAPI",OPERATIONS:"Восстановление по плану поставки",REUSE:"Повторное использование",DERIVE:"Сборка по правилам",CONTRACT_COMPILER:"Сборка по контракту",COLLECTIVE_INTEGRATION:"Исправление по правилу",VERIFY:"Проверка",DELTA:"Правка",GENERATE:"Создание",CONSULT:"Консультация",UNIT_REUSE:"Перенос модульных тестов",HTTP_TEST_COMPILER:"Сборка HTTP-тестов"};
const findings:Record<string,string>={UNIT_FILE:"нет привязанного модульного теста",UNIT_SCENARIO:"нет модульной проверки сценария",UNCOVERED:"нет обязательной связи",LONG_LINE:"длинные строки",LONG_METHOD:"длинные методы",MANY_PARAMETERS:"много параметров",TAB_INDENT:"табуляция",TRAILING_SPACE:"пробелы в конце строк",EMPTY_CATCH:"пустые catch",CONSOLE:"вывод в консоль",UNVERIFIED_JAVA:"файлы без полного разбора"};
const risks:Record<string,string>={API_CHANGE:"изменение API",DATA_CHANGE:"данные",SECURITY:"контроль доступа",DEPLOYMENT:"поставка",HANDOFF:"переданы замечания",REMARKS:"доработка",BASELINE:"базовые проверки"};
const names=(values:string[])=>values.length?values.join(" · "):"—";
export function CoveragePanel({detail}:{detail:Detail}){
 const [gaps,filter]=useState(false);
 const graph=projectGraph(detail);
 const proof=coverage(detail,graph);
 const {rows,missing,sha,plan,receipt,measures,audits}=proof;
 const report=benchmark(detail,Object.keys(artifactNames),graph,proof);
 const done=rows.filter(r=>r.status==="Выполнен").length;
 return <details className="panel delivery"><summary>Покрытие требований · выполнено сценариев {done} из {rows.length}</summary>
 <RunMetrics report={report}/>
 <p>{sha?"Проверен коммит "+sha.slice(0,12):"Нет привязанного отчёта Sandbox для текущего коммита и редакций."} Успешная сборка сама по себе не подтверждает отдельные сценарии.</p>
 <p><b>Покрытие Java · JaCoCo</b> {measures.length?names(measures.map(m=>m.label+" "+m.hit+" из "+m.total+" ("+(m.hit*100/m.total).toFixed(1)+"%)")):"Нет измерений для текущей сборки"}</p>
 {!!audits.length&&<details><summary>Автоматические проверки по этапам</summary>
 <p>Показаны последние редакции. Число найденных тестов не подтверждает их выполнение.</p>
 <div className="delivery-scroll"><table><thead><tr><th>Этап и редакция</th><th>Объекты и связи</th><th>Файлы и тесты</th><th>Замечания</th></tr></thead>
 <tbody>{audits.map(({stage,version,audit:a,mode})=><tr key={stage}><td>{artifactNames[stage]??stage} · {version}<small>{mode&&modes[mode]}</small></td>
 <td>{a.objects} объектов · {a.edges} связей
 {a.model&&<details><summary>Проверено повторно · {a.model.executed} · использовано из кеша · {a.model.reused}</summary>
 <p>Типизировано · {a.model.typed}. В исходном формате · {a.model.legacy}. Блокировка по связям · {a.model.blocked}.</p>
 <p>Уровней графа · {a.model.waves}. Максимум независимых объектов на уровне · {a.model.width}.</p>
 {!!a.model.blockedIds.length&&<small>Требуют проверки ссылок · {a.model.blockedIds.join(", ")}</small>}
 {!!a.model.recomputed.length&&<small>Вычислены · {a.model.recomputed.join(", ")}</small>}
 <small>Показаны первые 24 ID каждой группы. Отпечаток проверки · {a.model.digest.slice(0,12)}</small></details>}</td><td>{a.files} файлов{a.javaFiles>0&&<small>Java · {a.javaFiles} · тестов {a.tests}</small>}</td>
 <td>{names(Object.entries({"Не найдена цель":a.unresolved,"Повтор ID":a.duplicateIds,"Без привязки":a.unboundFiles,"Зависит от цикла":a.cycles,...a.findings}).filter(([,n])=>n>0).map(([k,n])=>(findings[k]??k)+" · "+n))}<small>{a.examples.join(", ")}</small></td></tr>)}</tbody></table></div></details>}
 {plan&&<details><summary>Источник ожиданий</summary>SHA-256 плана проверок <code>{plan}</code>{receipt&&<p>Квитанция {receipt}</p>}</details>}
 {!!missing.length&&<p role="status">Нет связи со сценарием · {names(missing)}</p>}
 {!rows.length?<p>Для матрицы нужен тест-план со сценариями.</p>:<>
 <label className="inline"><input type="checkbox" checked={gaps} onChange={e=>filter(e.target.checked)}/> Только неподтверждённые</label>
 <div className="delivery-scroll"><table><thead><tr><th>Требование и работы</th><th>Сценарий и критерий</th><th>Ожидание</th><th>Результат и файл</th></tr></thead>
 <tbody>{rows.filter(r=>!gaps||r.status!=="Выполнен").map(r=><tr key={r.id}>
 <td>{names(r.requirements)}<small>{names(r.tasks)}</small></td><td>{r.title}<small>{names(r.criteria)}</small></td><td>{r.expected}</td>
 <td><strong data-ok={r.status==="Выполнен"}>{r.status}</strong><small>{names(r.files)}</small></td></tr>)}</tbody></table></div></>}
 </details>;
}
export function Retrospective({detail}:{detail:Detail}){
 const issues=problems(detail),groups=routes(detail.passport?.usage??[]);
 const causes=detail.work.filter(w=>w.operation==="collective.plan").flatMap(w=>meta(w).rootCauses??[]);
 return <details className="delivery" open><summary>Ретроспектива · группы проблем {issues.length}</summary>
 <p>Повторы после ошибок и текущие остановки. Предложения можно перенести в навыки роли после проверки владельцем.</p>
 {issues.map((p,i)=><div className="notice" key={i}><strong>{artifactNames[p.stage]??p.stage} · {roles[p.role]??p.role} · {p.count}</strong> <code>{p.code}</code><p>{p.action}</p></div>)}
 {!!causes.length&&<details><summary>Общие исправления · {causes.length}</summary>{causes.map((c,i)=><p key={i}>{c.severity} · {names(c.ids)}</p>)}</details>}
 <details><summary>Почему выбран этот режим работы</summary>
 {detail.work.map(w=>{
   const info=meta(w).inference,p=info?.context?.delivery,mode=info?.modelCalled===false?info.mode:p?.mode;
   if(!mode||!modes[mode])return null;
   const step=detail.route?.steps.find(s=>s.id===w.activityId);
   return <p key={w.taskId}><b>{artifactNames[step?.artifactType??""]??opLabel(w.operation)} · {modes[mode]}{info?.modelCalled===false?" · без вызова модели":""}</b>
    {p?<><small>{p.risk==="HIGH"?"Повышенный риск":p.risk==="MEDIUM"?"Средний риск":"Обычный риск"} · {names(p.reasons.map(x=>risks[x]??x))} · версия практик {p.practiceVersion}</small>{p.lens}{p.matrixSha256&&<small>Матрица сценариев · {p.matrixSha256.slice(0,12)} · обязательств {Object.keys(p.obligations??{}).length}</small>}</>:null}</p>;
 })}</details>
 <details><summary>Затраты по причинам вызовов и стратегиям</summary>
 <p>Вход включает кеш. При пропусках показана нижняя граница. Сопоставляйте принятые редакции и проверки в сравнении запусков.</p>
 <div className="delivery-scroll"><table><thead><tr><th>Этап и роль</th><th>Причина</th><th>Стратегия и модель</th><th>Вызовы</th><th>После сбоя</th><th>Токены</th></tr></thead>
 <tbody>{groups.map((g,i)=><tr key={i}><td>{artifactNames[g.stage]??g.stage}<small>{roles[g.role]??g.role}</small></td>
 <td>{why[g.reason]??g.reason}<small>{opLabel(g.operation)}</small></td><td>{g.strategy}<small>{g.model}</small></td>
 <td>{g.calls}</td><td>{g.failures}</td><td>{g.unknown?"≥ ":""}{g.tokens.toLocaleString("ru-RU")}{!!g.unknown&&<small>Без замера · {g.unknown}</small>}</td></tr>)}</tbody></table></div></details>
 </details>;
}

function RunMetrics({report:r}:{report:ReturnType<typeof benchmark>}){
 const fmt=(n:number)=>n.toLocaleString("ru-RU");
 const label={OVER:"Выше цели",UNKNOWN:"Итог пока не подтверждён",WITHIN:"В пределах цели"};
 const amount=(n:number,missing:number)=>!n&&!missing?"—":(missing?"≥ ":"")+fmt(n);
 const data=encodeURIComponent(JSON.stringify({...r,targets},null,2));
 return <details><summary>Расход по этапам · принято {r.accepted} из {Object.keys(artifactNames).length} · вызовов {fmt(r.total.calls)} · токенов {amount(r.total.tokens,r.total.missing)}</summary>
 <p>Вход вместе с кешем и выход за все попытки. Порций после первой · {r.total.pages}. Исправлений формата · {r.total.formats}. Вызовов с неполными данными · {r.total.missing}.</p>
 <div className="delivery-scroll"><table><thead><tr><th>Этап</th><th>Принято объектов</th><th>Вызовы</th><th>Токены</th><th>На объект</th><th>Что проверить</th></tr></thead>
 <tbody>{r.rows.map(row=><tr key={row.stage}><td>{artifactNames[row.stage]??"Другие операции"}</td>
 <td>{row.accepted?row.count:"—"}</td><td>{row.calls||"—"}</td><td>{amount(row.tokens,row.missing)}</td><td>{row.perObject==null?"—":fmt(row.perObject)}</td>
 <td>{names([row.incomplete&&"Сверить редакции",row.broken&&"Связи с объектами",row.missing&&"Неполные замеры",row.recurring&&"Повтор одной причины в задании",row.formats&&"Формат ответа",row.repeatedBytes&&("Повторная передача · "+fmt(row.repeatedBytes)+" Б")].filter(Boolean) as string[])}</td>
 </tr>)}</tbody></table></div>
 <p>На объект делим весь расход этапа на число объектов последней принятой редакции, если она актуальна и замеры полны.</p>
 <details><summary>Цели для калькулятора</summary>
 {r.clock?<p>Длительность · {(r.clock.elapsedMs/60000).toFixed(1)} мин. Только ожидание человека · {(r.clock.humanOnlyMs/60000).toFixed(1)} мин. Остальное время · {(r.clock.automaticMs/60000).toFixed(1)} мин.</p>:<p>Для замера времени нужен завершённый процесс с полным журналом.</p>}
 {(["resume","clean"] as const).map(k=><p key={k}><b>{k==="resume"?"Продолжение":"Чистый запуск"} · {label[r[k]]}</b> · до {targets[k].minutes} мин, {targets[k].calls} вызовов шлюза, {fmt(targets[k].tokens)} токенов и {targets[k].formats} исправлений формата.</p>)}
 <p>Для итога нужны завершённый процесс, принятые этапы, полные замеры, связи требований и успешные сценарии текущей сборки. Сравнение включает все вызовы с начала запуска. Время включает очереди, остановки и восстановление. Вычитаются только интервалы заданий человека без одновременной автоматики.</p>
 <a download="sdlc-benchmark.json" href={"data:application/json;charset=utf-8,"+data}>Скачать показатели без содержимого документов</a></details></details>;
}
