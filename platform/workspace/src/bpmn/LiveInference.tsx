import type {Passport,Usage} from "./runtime-api";
import {artifactNames,roles} from "./RuntimeRoute";
import {measured} from "./live-usage";

const modes:Record<string,string>={fresh:"Новая",resume:"Продолжена",review:"Ревью",fallback:"По черновику",compact:"Смена по расходу"};
const n=(x:number)=>x.toLocaleString("ru-RU");
const names=(keys:string[])=>keys.map(k=>artifactNames[k]??({draft:"Черновик",knowledge:"Знания",assignment:"Задание",skills:"Навыки",passports:"Паспорта"} as Record<string,string>)[k]??k).join(", ");
function Tokens({rows}:{rows:Usage[]}){
 const t=measured(rows);
 return <>{t.known?<><b>{n(t.total)}</b> · вход {n(t.input)} (кэш {t.split?n(t.cached):"нет данных"}{t.split>0&&t.split<t.known?" частично":""}) · выход {n(t.output)}</>:"ожидаем замеров"}
  {!!t.missing&&<> · без показаний {t.missing}</>}</>;
}
export function LiveInference({data,stale}:{data:Passport;stale:boolean}){
 const live=data.live??[],rows=data.usage;
 if(!live.length&&!rows.length&&!stale)return null;
 return <section className="panel run-passport" aria-label="Контекст, сессии и токены">
  {stale&&<p role="alert">Связь прервана. Показаны последние доступные данные.</p>}
  <div><strong>Токены запуска</strong> · <Tokens rows={rows}/></div>
  {live.map((call,i)=>{
   const m=call.memory;
   const stage=rows.filter(r=>r.stage===call.stage);
   return <div key={call.taskKey+call.operation+i} className="notice">
    <strong>{names([call.stage])} · {roles[call.role]??call.role} · {n(call.seconds)} с</strong>
    <div>Сессия · {m?modes[m.mode]??(m.connected?"режим не сообщён":"ожидаем подключения"):"без данных MCP"}</div>
    <div>Запрос · {n(call.requestBytes)}{call.limit>0?" из "+n(call.limit):""} Б</div>
    {m&&<>
     <div>Общая память · объектов {n(m.objects)} · обращений {m.calls} · чтений {m.reads} · передано {n(m.bytes)} Б</div>
     <div>Из сессии · страниц {m.reused} ({n(m.reusedBytes)} Б) · пропущено инструкций {n(m.omitted)} Б</div>
     <div>Прочитано через MCP · {names(m.delivered)||"пока нет данных"}</div>
     <details><summary>Доступны материалы этапов · {call.available.length}</summary>{names(call.available)||"Нет закреплённых этапов"}</details>
    </>}
    <div>Токены этапа · <Tokens rows={stage}/></div>
    {call.taskKey&&<div>Токены задания · <Tokens rows={stage.filter(r=>r.taskKey===call.taskKey)}/></div>}
    <small>Обновление каждые 5 с. Токены текущего вызова войдут в итог после ответа шлюза.</small>
   </div>;
  })}
  {!live.length&&!!rows.length&&<details><summary>Последний вызов · {names([rows.at(-1)!.stage])} · {roles[rows.at(-1)!.role]??rows.at(-1)!.role}</summary>
   <Tokens rows={rows.slice(-1)}/> · запрос {n(rows.at(-1)!.requestBytes??0)} Б · MCP {n(rows.at(-1)!.mcpBytes??0)} Б
  </details>}
 </section>;
}
