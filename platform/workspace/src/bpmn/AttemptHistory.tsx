import {preflightGuidance,exitGuidance} from "./retry-guidance";
import {useState} from "react";
import type {AuthoringConnection} from "./authoring-api";
import {attempts,checkService,type Attempt,type Recovery,type Work} from "./runtime-api";

const labels:Record<string,string>={CLAIMED:"Начато",COMPLETE:"Завершено",PENDING:"В очереди",UNKNOWN:"Остановлено",CANCELLED:"Отменено"};
const categories:Record<string,string>={CODEX_EXIT:"Процесс CLI завершился с ошибкой",REVIEW_RESPONSE:"Ответ получен. Заключение не прошло проверку формата.",CODEX_EVENT:"Codex завершил работу. Адаптер отклонил ответ из-за неожиданного события в журнале. Повтор вызовет модель заново.",OUTPUT_SIZE:"Ответ получен, но превышает лимит длины",INTERRUPTED:"Исполнение прервано",STORAGE:"Не удалось сохранить результат",ACCESS:"Нет доступа",ACTIVE:"Проверка ещё выполняется",TIMEOUT:"Ответ не получен вовремя",LIMIT:"Достигнут лимит",TRANSPORT:"Не подтверждён ответ сервиса",UNCERTAIN:"Нужна сверка результата",CONFLICT:"Данные изменились",CONTENT:"Нужно проверить содержимое",UNCLASSIFIED:"Причину установить не удалось"};
export function AttemptHistory({connection,id,w,info,canCheck}:{connection:AuthoringConnection;id:string;w:Work;info?:Recovery;canCheck:boolean}){
 const [rows,setRows]=useState<Attempt[]>(),[more,setMore]=useState(false),[busy,setBusy]=useState(false),[error,setError]=useState(""),[health,setHealth]=useState("");
 const kind=info?.component==="PostgreSQL"?"postgres":info?.component==="GitHub"?"github":info?.component==="Kaneo"?"kaneo":w.kind==="AGENT"?"models":w.operation==="knowledge.pin"?"knowledge":["artifact.validate","sandbox.test"].includes(w.operation)?"tools":"postgres";
 async function load(offset:number){
  setBusy(true);setError("");
  try{
   const page=await attempts(connection,id,w.taskId,offset);
   setRows(old=>[...(offset?old??[]:[]),...page.slice(0,50)]);setMore(page.length>50);
  }catch{setError("Журнал недоступен. Повторите чтение.");}finally{setBusy(false);}
 }
 async function check(){
  setBusy(true);setHealth("");
  try{const r=await checkService(connection,id,kind);
   setHealth(r.ok?(kind==="tools"?"Tool Gateway отвечает. Sandbox не запускался.":kind==="models"?"Профиль, версия CLI, вход и временная папка проверены. Квота и доступность облачной модели не проверялись.":"Подключение доступно."):
    r.error==="project-model-changed"?"Профиль запуска не совпадает с каталогом Model Gateway. Сверьте версию и SHA профиля. Проверка не расходует попытки.":
    preflightGuidance(r.error??"")||"Проверка подключения · "+r.error);
  }catch{setHealth("Нет ответа от сервиса проверки.");}finally{setBusy(false);}
 }
 return <>
 {info&&w.state==="UNKNOWN"&&<div className="notice" role="status">
  <strong>{info.component} · {categories[info.category]??"Операция прервана"}</strong>
  {canCheck&&info.category!=="REVIEW_RESPONSE"&&<button type="button" disabled={busy} onClick={()=>void check()}>Проверить подключение</button>}
  {health&&<p>{health}</p>}
 </div>}
 <details onToggle={e=>{if(e.currentTarget.open&&!busy)void load(0);}}>
  <summary>Журнал попыток</summary>
  {error&&<p role="alert">{error}</p>}
  {busy&&<p>Проверяем…</p>}
  {!busy&&rows?.length===0&&<p>Для этого шага ещё нет записей. Журнал ведётся с момента обновления.</p>}
  {rows?.map((row,i)=><p key={i}><strong>{row.attempt} · {labels[row.state]??row.state}</strong> · {new Date(row.at).toLocaleString("ru-RU")} · {row.actor}
   {row.elapsedMs!==undefined&&" · "+(row.elapsedMs/1000).toFixed(1)+" с"} {row.code&&<><code>{row.code}</code> {exitGuidance(row.code)}</>}{row.checkpoint&&" · результат сохранён"}</p>)}
  {more&&<button disabled={busy} type="button" onClick={()=>void load(rows?.length??0)}>Следующие записи</button>}
 </details></>;
}
