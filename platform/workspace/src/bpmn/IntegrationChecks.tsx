import {preflightGuidance} from "./retry-guidance";
import {useRef,useState} from "react";
import {api,ApiFailure,errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import {type Settings} from "./project-api";

import "./integrations.css";

const kinds=["github","kaneo","models","knowledge","tools","postgres"] as const;
type Kind=typeof kinds[number];
type Target={projectId:string;version:number}|{runId:string}|{projectId?:never};
type Result={ok:boolean;checkedAt:string;error?:string;fingerprint?:string;temporary?:boolean;
 family?:string;expires?:string;login?:string;accountPush?:boolean;version?:string;codex?:boolean};
const errors:Record<string,string>={
 "integration-stale":"Подключение уже изменилось. Повторите проверку.",
 "integration-credential":"Проверьте тип и формат ключа. Для GitHub нужен персональный токен.",
 "integration-account":"Не удалось определить владельца токена.",
 "integration-owner":"Владелец токена не совпадает с оператором пилота.",
 "integration-network":"Сервис не ответил. Проверьте запуск и сетевое подключение.",
 "integration-receipts":"Хранилище квитанций не подтвердило проверку.",
 "integration-unavailable":"Проверку выполнить не удалось.",
 "integration-http-401":"Сервис не принял ключ подключения.",
 "integration-http-403":"Недостаточно прав для проверки.",
 "integration-http-503":"Сервис или его хранилище недоступны.",
 "bpmn-git-base-changed":"Ветка изменилась с момента фиксации версии. Сверьте паспорт.",
 "bpmn-kaneo-project":"Проект не найден в команде или архивирован."
};
function describe(s:Settings):Record<Kind,[string,string,string]>{
 return {
  github:["GitHub",s.github.repository+" · "+s.github.baseBranch,"Проверены аккаунт, репозиторий и базовая версия ветки."],
  kaneo:["Kaneo",[s.kaneo.openStatus,s.kaneo.reworkStatus,s.kaneo.doneStatus].join(" → "),"Проверены проект, команда и колонки. Новые задачи не создавались."],
  models:["Модели и Codex",[...new Set(Object.values(s.models).map(m=>m.profile+" · "+m.revision))].join(", "),"Профили ролей и версии моделей совпадают с каталогом."],
  knowledge:["База знаний","Поиск · "+s.query,"Сервис знаний доступен. Поиск по документам не запускался."],
  tools:["Tool Gateway","Хранилище квитанций","Шлюз подтвердил доступ к чтению квитанций. Код не запускался."],
  postgres:["PostgreSQL","База оркестратора","Сервер базы данных ответил на запрос."]
 };
}

function Credential({kind,result,submit,busy}:{kind:Kind;result:Result;submit:(value:string)=>void;busy:boolean}){
 const field=useRef<HTMLInputElement>(null);
 const [open,setOpen]=useState(false);
 if(!result.fingerprint||!(kind==="github"||kind==="kaneo"))return null;
 const git=kind==="github";
 return <section className="integration-access">
  <small>{result.family??"Ключ доски"} · отпечаток <b>{result.fingerprint}</b> · {result.temporary?"до перезапуска":"из настроек запуска"}</small>
  {result.login&&<p>{result.login} · {result.accountPush===undefined?"права аккаунта не указаны":result.accountPush?"у аккаунта есть право записи":"у аккаунта нет права записи"}{result.expires&&" · срок до "+result.expires}</p>}
  {git?<p>Для публикации нужен доступ токена к этому репозиторию и <b>Contents → Read and write</b>. Проверка чтения не подтверждает запись. <a target="_blank" rel="noreferrer" href="https://github.com/settings/personal-access-tokens">Настройки GitHub ↗</a></p>:<p>Проверяется ключ исполнителя. Права на изменение задач не проверялись.</p>}
  {!open?<button disabled={busy} onClick={()=>setOpen(true)}>Обновить учётные данные</button>:
   <form onSubmit={e=>{
    e.preventDefault();
    const input=field.current;
    if(!input||busy||!input.value)return;
    const value=input.value;
    input.value="";
    setOpen(false);
    submit(value);
   }}>
    <label>{git?"Новый персональный токен GitHub":"Новый ключ исполнителя Kaneo"}
     <input type="password" autoComplete="new-password" spellCheck={false} ref={field} required minLength={20} maxLength={1024}/>
    </label>
    <p>После проверки чтения ключ будет применён ко всем запускам команды для {git?"этого репозитория":"этого проекта Kaneo"}. При перезапуске снова используется ключ из настроек запуска.</p>
    <div className="actions"><button type="submit" className="primary" disabled={busy}>Проверить и применить</button>
     <button type="button" onClick={()=>setOpen(false)}>Отмена</button></div>
   </form>}
 </section>;
}

export function IntegrationChecks({c,settings,target}:{c:AuthoringConnection;settings:Settings;target:Target}){
 const [rows,setRows]=useState<Partial<Record<Kind,Result>>>({});
 const [running,setRunning]=useState<Partial<Record<Kind,boolean>>>({});
 const [notice,setNotice]=useState<Partial<Record<Kind,string>>>({});
 const cards=describe(settings);
 const busy=kinds.some(k=>running[k]);
 async function probe(kind:Kind,credential?:string){
  const mark=(text:string)=>setNotice(old=>({...old,[kind]:text}));
  setRunning(old=>({...old,[kind]:true}));
  mark("");
  try{
   const response=await api<Result>(c.token,"/v1/bpmn/teams/"+encodeURIComponent(c.team.id)+"/runtime/integrations/"+kind,
    credential?{...target,credential,expected:rows[kind]?.fingerprint,confirm:true}:target);
   setRows(old=>({...old,[kind]:response}));
   if(credential)mark(response.ok?"Ключ применён.":"Ключ не применён. Проверьте текущее подключение.");
  }catch(e){
   setRows(old=>({...old,[kind]:undefined}));
   mark(credential?"Смена ключа не подтверждена. Проверьте отпечаток ещё раз.":errorText(e));
  }finally{setRunning(old=>({...old,[kind]:false}));}
 }
 return <div className="integration-board">
  <div className="integration-bar"><p>Проверка не создаёт веток и задач и не расходует токены модели.</p>
   <button className="primary" disabled={busy} onClick={()=>kinds.forEach(k=>void probe(k))}>Проверить все</button>
  </div>
  {kinds.map(k=>{
   const row=rows[k],code=row?.error??"",[title,targetName,message]=cards[k];
   return <article className="panel" key={k} aria-busy={!!running[k]}>
    <header><div><h3>{title}</h3><span>{targetName}</span></div>
     <div className="actions"><strong role="status" className={running[k]||!row?"":row.ok?"good":"bad"}>
      {running[k]?"Проверяем…":!row?"Не проверено":!row.ok?"Ошибка":k==="github"||k==="kaneo"?"Чтение доступно":"Доступно"}</strong>
      <button disabled={busy} aria-label={"Проверить "+title} onClick={()=>void probe(k)}>Проверить</button>
     </div>
    </header>
    {!running[k]&&row&&<>
     {row.ok?<p>{message} {row.version} {row.codex&&"Адаптер подтвердил версию CLI, вход и запись временных файлов. Квота провайдера не проверялась."}</p>:
      <p className="bad" role="alert">{errors[code]??(preflightGuidance(code)||errorText(new ApiFailure(503,code)))}</p>}
     <small>Проверено {new Date(row.checkedAt).toLocaleString("ru-RU")}</small>
     <Credential kind={k} result={row} busy={busy} submit={v=>void probe(k,v)}/>
    </>}
    {notice[k]&&<p role="status">{notice[k]}</p>}
   </article>;
  })}
 </div>;
}
