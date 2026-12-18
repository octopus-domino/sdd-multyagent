import {useState} from "react";
import {defaults,limits,simulateCapacity,type Capacity,type LoadStep} from "./capacity";
const titles:Record<keyof Capacity,string>={runs:"Одновременные запуски",gpu:"Слоты модели на GPU",people:"Согласующие",
 seconds:"Секунд на вызов",minutes:"Минут на решение",service:"Секунд на автоматику",failure:"Вероятность сбоя вызова, %",retries:"Повторов при сбое"};
export function CapacityPanel({plan}:{plan:LoadStep[]}){
 const [capacity,set]=useState(defaults);
 const [open,toggle]=useState(false);
 const mins=(n:number)=>(n/60).toLocaleString("ru-RU",{maximumFractionDigits:1});
 return <details onToggle={e=>toggle(e.currentTarget.open)}><summary>Очереди модели и согласующих</summary>
 <p>Одинаковые запуски стартуют одновременно и идут по выбранному пути до точки остановки. Страницы и повторы ждут своей очереди. Сервисные операции выполняются без очереди.</p>
 <div>{(Object.keys(limits) as (keyof Capacity)[]).map(k=><label key={k}>{titles[k]}
 <input type="number" min={limits[k][0]} max={limits[k][1]} value={Number.isNaN(capacity[k])?"":capacity[k]}
 onChange={e=>set({...capacity,[k]:e.currentTarget.valueAsNumber})}/></label>)}</div>
 {open&&(["low","high"] as const).map(bound=>{
  try{
   const r=simulateCapacity(plan,capacity,bound);
   return <p key={bound}><b>{bound==="low"?"Минимум вызовов":"Верхняя оценка вызовов"}</b> · до последней остановки {mins(r.end)} мин · ожидание модели суммарно {mins(r.waitGpu)} мин · согласующих {mins(r.waitHuman)} мин · {r.calls} вызовов · {r.tokens.toLocaleString("ru-RU")} токенов. Исчерпали повторы {r.stopped} из {r.runs} запусков.</p>;
  }catch{return bound==="low"?<p key={bound} role="alert">Проверьте диапазоны целых чисел.</p>:<p key={bound}>Допустимо до 100 000 событий за прогон.</p>;}
 })}
 <small>Показаны отдельные P90 по 64 симуляциям и общее число остановок из-за сбоев. Длительности заданы вручную. Сбои независимы, каждый повтор расходует полную оценку вызова. Ранний отказ сокращает время. Расчёт не меняет настройки запуска.</small>
 </details>;
}
