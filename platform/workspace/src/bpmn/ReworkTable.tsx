import {recorded} from "./rework-control";
import {ReworkControl} from "./ReworkControl";
import type {Detail} from "./runtime-api";
import {reworkHistory} from "./rework";

const labels:Record<string,string>={APPLIED:"Внесено",OPEN:"Открыто",REJECTED:"Отклонено",PASS:"Пройдена",FAIL:"Есть ошибки",ERROR:"Ошибка проверки"};
export function ReworkTable({detail}:{detail:Detail}){
 const history=reworkHistory(detail);
 const work=new Map(detail.work.map(w=>[w.taskId,w]));
 if(!history.length)return null;
 return <section className="artifact-document">
  <h3>Замечания и доработки</h3>
  <p className="muted tiny">Проверка относится ко всей редакции. «Внесено» означает, что изменился указанный или связанный объект.</p>
  {history.map((item,i)=><details key={item.id} open={i===0}>
   <summary>{item.stage} · {item.sha.slice(0,10)} · замечаний {item.rows.length} · проверка редакции {item.verdict?(labels[item.verdict]??item.verdict):"без результата"}</summary>
   {work.has(item.id)&&<ReworkControl work={work.get(item.id)!}/> }
   {item.importedFrom&&!(work.has(item.id)&&recorded(work.get(item.id)!))&&<p>Доработка продолжена из сохранённого черновика · {item.importedFrom==="parts-1"?"сборка по частям":"объектная сборка"}</p>}
   {Object.entries(item.kept??{}).map(([path,reason])=><p key={path}>Сохранён исходный файл {path} · {reason}</p>)}
   {item.pagesPerCall!=null&&<p>Замечания · {item.pagesPerCall?"через MCP, получены все страницы за вызов ("+item.pagesPerCall+")":"целиком в задании"}</p>}
   <p>Выходные токены задания с повторами · {item.output===null?"нет замера":(item.incomplete?"≥ ":"")+item.output.toLocaleString("ru")}
    {item.estimate!==null&&<> · изменения {item.deltaBytes} Б · целые объекты {item.fullBytes} Б · {item.estimate<0?"дополнительный расход":"экономия"} ≈ {Math.abs(item.estimate)} ток.</>}</p>
   {item.estimate!==null&&<p className="muted tiny">Оценка по размеру принятых изменений и полных изменённых объектов, 4 байта на токен. Без пояснений, входа и повторов.</p>}
   {!!item.allowedFullRewrite?.length&&<p>Разрешена полная замена · {item.allowedFullRewrite.join(", ")}</p>}
   <div style={{overflowX:"auto"}}><table style={{width:"100%",overflowWrap:"anywhere"}}><thead><tr>
    <th>Замечание</th><th>Цель</th><th>Ответ автора</th><th>Изменённые объекты</th><th>Проверка редакции</th>
   </tr></thead><tbody>{item.rows.map(row=><tr key={row.id}>
    <td><strong>{row.id}</strong> {row.observation}{row.recommendation&&<p>{row.recommendation}</p>}</td>
    <td>{row.target}</td><td><strong>{labels[row.status]??row.status}</strong> {row.rationale}</td>
    <td>{row.changes?.join(", ")||"—"}</td><td>{item.verdict?(labels[item.verdict]??item.verdict):"Нет результата"}</td>
   </tr>)}</tbody></table></div>
  </details>)}
 </section>;
}
