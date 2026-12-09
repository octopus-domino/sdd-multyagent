import {useMemo,useRef,useState} from "react";
import {AssistantRuntimeProvider,useLocalRuntime,ThreadPrimitive,MessagePrimitive,ComposerPrimitive,AuiIf,type ChatModelAdapter} from "@assistant-ui/react";
import {request,errorText} from "./api";
import {parseConsultEvents} from "./consult-events";
import {roleNames} from "./view-model";
import type {ConsultMeta,Identity} from "./types";

/** Реальная библиотека assistant-ui управляет историей и вводом; облачный runtime не подключён. */
function Conversation({token,role,service}:{token:string;role:string;service:string}) {
  const thread=useRef(crypto.randomUUID());
  const context=useRef<string|null>(null);
  const [meta,setMeta]=useState<ConsultMeta|null>(null);
  const [error,setError]=useState("");
  const adapter=useMemo<ChatModelAdapter>(()=>({
    async run({messages,abortSignal}) {
      setError("");
      try {
        const runId=crypto.randomUUID();
        const payload={threadId:thread.current,runId,state:{contextPackageId:context.current},
          messages:messages.map(m=>({id:m.id,role:m.role,content:m.content.map(p=>p.type==="text"?p.text:"").join("\n")})),
          tools:[],context:[],forwardedProps:{role,service}};
        if(payload.messages.length>12) throw new Error("History limit");
        const response=await request(token,"/v1/workspace/consult",{method:"POST",body:JSON.stringify(payload),signal:abortSignal,
          headers:{Accept:"text/event-stream, application/json"}});
        const result=parseConsultEvents(await response.text(),thread.current,runId);
        context.current=result.meta.contextPackageId;
        setMeta(result.meta);
        return {content:[{type:"text",text:result.text}]};
      } catch(e) {
        setError(payloadLimit(e)? "Достигнут предел истории. Начните новую консультацию.":errorText(e));
        throw e;
      }
    },
  }),[token,role,service]);
  const runtime=useLocalRuntime(adapter);
  return <div className="consult-grid">
    <section className="panel chat-panel">
      <AssistantRuntimeProvider runtime={runtime}>
        <ThreadPrimitive.Root className="chat-root">
          <ThreadPrimitive.Viewport className="messages">
            <AuiIf condition={s=>s.thread.isEmpty}><div className="empty"><h3>Задайте вопрос цифровому двойнику</h3><p>Первый вопрос определяет пакет знаний диалога.</p></div></AuiIf>
            <ThreadPrimitive.Messages>{({message})=><MessagePrimitive.Root className={"bubble "+(message.role==="user"?"human":"agent")}>
              <span className="eyebrow">{message.role==="user"?"Вы":roleNames[role]}</span>
              <div className="message-text"><MessagePrimitive.Parts/></div>
            </MessagePrimitive.Root>}</ThreadPrimitive.Messages>
            <AuiIf condition={s=>s.thread.isRunning}><p role="status" className="muted">Локальная модель готовит ответ…</p></AuiIf>
          </ThreadPrimitive.Viewport>
          {error&&<p role="alert" className="notice error">{error}</p>}
          <ComposerPrimitive.Root className="composer">
            <ComposerPrimitive.Input aria-label="Сообщение цифровому двойнику" placeholder="Вопрос (до 1000 символов)" rows={3} maxLength={1000}/>
            <ComposerPrimitive.Send className="primary">Отправить</ComposerPrimitive.Send>
          </ComposerPrimitive.Root>
        </ThreadPrimitive.Root>
      </AssistantRuntimeProvider>
    </section>
    <aside className="panel"><h3>Источники последнего ответа</h3>
      {meta?<><p>Модель: <strong>{meta.modelRevision}</strong></p><p className="mono tiny">{meta.modelSha256}</p>
        <p>Пакет: <span className="mono tiny">{meta.contextPackageId}</span></p>
        {meta.sources.map((s,i)=><div className="source-item" key={s.documentId+":"+s.revision+":"+i}><strong>{s.documentId}</strong> · {s.revision}<p className="tiny muted wrap">{s.source} · {s.sourceRevision}</p></div>)}
        <p className="muted tiny">Это реально переданные материалы, а не подтверждение правильности ответа.</p></>:<p className="muted">Появятся после первого ответа.</p>}
    </aside>
  </div>;
}
/** Отдельно распознаёт локальный предел диалога. */
function payloadLimit(error:unknown):boolean {return error instanceof Error&&error.message==="History limit";}
/** Выбор роли ограничен серверным списком разрешений. При смене создаётся новый диалог. */
export function Consultation({token,me}:{token:string;me:Identity}) {
  const roles=me.roles.filter(r=>me.permissions.includes("consult:"+r.role));
  const [role,setRole]=useState(roles[0]?.role??"");
  const [service,setService]=useState("");
  const [active,setActive]=useState<{role:string;service:string;nonce:number}|null>(null);
  if(!roles.length) return <section className="panel empty"><h2>Консультации недоступны</h2><p>Оператор должен назначить персональную цифровую роль.</p></section>;
  return <><header className="page-heading"><div><span className="eyebrow">Личное рабочее место</span><h1>Мой цифровой двойник</h1><p>Консультации без изменения задач, кода и согласований.</p></div></header>
    <section className="panel consult-config">
      <label>Цифровая роль<select value={role} onChange={e=>setRole(e.target.value)}>{roles.map(r=><option key={r.role} value={r.role}>{roleNames[r.role]}</option>)}</select></label>
      <label>Идентификатор микросервиса<input value={service} onChange={e=>setService(e.target.value)} placeholder="certificate-validation" maxLength={128}/></label>
      <button className="primary" disabled={!role||!/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/.test(service)} onClick={()=>setActive({role,service,nonce:Date.now()})}>{active?"Новый диалог":"Начать диалог"}</button>
    </section>
    <p className="notice">История консультации хранится в памяти вкладки до выхода или переключения раздела. До 12 сообщений, без инструментов и без облачного хранения. При новом вопросе о других знаниях начните новый диалог.</p>
    {active&&<Conversation key={active.nonce} token={token} role={active.role} service={active.service}/>}
  </>;
}
