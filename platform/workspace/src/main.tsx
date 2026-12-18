import {KeycloakLogin} from "./KeycloakLogin";
import {lazy,Suspense,useState,type FormEvent} from "react";
import {createRoot} from "react-dom/client";
import {api,errorText} from "./api";
import {usePoll} from "./usePoll";
import {Artifacts,SafeMarkdown} from "./Artifacts";
import {Approval,Evidence} from "./Approvals";
import {Consultation} from "./Consultation";
import {KnowledgeWorkspace} from "./KnowledgeWorkspace";
import {ApprovalSettings,ApprovalInbox,RunApprovals} from "./ApprovalWorkspace";
import {activeRole,can,roleNames,stageNames,statusNames,stepNames} from "./view-model";
import type {Details,Identity,Page,RunRow,Status,Summary} from "./types";
import "./styles.css";

const ProcessWorkspace=lazy(()=>import("./bpmn/ProcessWorkspace"));
const TeamProcessShell=lazy(()=>import("./bpmn/TeamProcessShell"));
type Session={token:string;me:Identity};
type Screen="dashboard"|"stories"|"inbox"|"agents"|"consult"|"approvalSettings"|"knowledge"|"processes";
const nav:Record<Screen,string>={dashboard:"Рабочий стол",stories:"Пользовательские истории",inbox:"Согласования",agents:"Цифровые роли",consult:"Мой цифровой двойник",approvalSettings:"Настройки согласований",knowledge:"База знаний",processes:"Управление инженерным процессом"};
const icons:Record<Screen,string>={dashboard:"▦",stories:"▤",inbox:"✓",agents:"◇",consult:"◉",approvalSettings:"⚙",knowledge:"▥",processes:"↗"};
function StatusPill({status}:{status:Status}){return <span className={"status "+status.toLowerCase()}>{statusNames[status]??status}</span>;}
function Login({onLogin}:{onLogin:(session:Session)=>void}){
  const [token,setToken]=useState(""),[busy,setBusy]=useState(false),[error,setError]=useState("");
  async function submit(e:FormEvent){e.preventDefault();setBusy(true);setError("");try{const me=await api<Identity>(token.trim(),"/v1/workspace/me");onLogin({token:token.trim(),me});setToken("");}catch(e){setError(errorText(e));}finally{setBusy(false);}}
  return <div className="login"><div className="login-copy"><div className="brand-mark">SDD</div><span className="eyebrow">Инженерная платформа</span><h1>Работа людей<br/>и цифровых двойников</h1><p>Одна история, единый контекст, проверяемые результаты и решения ответственных сотрудников.</p><div className="login-features"><span>Закрытый контур</span><span>Версии артефактов</span><span>Человеческие согласования</span></div></div><form className="panel login-form" onSubmit={submit}><span className="eyebrow">Локальный пилот</span><h2>Вход в рабочее пространство</h2><p className="muted">Введите личный токен пилота, выданный оператором. Роль и права определяются сервером.</p><label>Токен доступа<input type="password" autoComplete="off" required minLength={32} maxLength={1024} value={token} onChange={e=>setToken(e.target.value)}/></label>{error&&<p role="alert" className="notice error">{error}</p>}<button className="primary" disabled={busy||token.trim().length<32}>{busy?"Проверка…":"Войти"}</button><p className="tiny muted">Токен остаётся только в памяти вкладки. Не используйте промышленную учётную запись.</p></form></div>;
}
function CreateRun({token,onCreated,onCancel}:{token:string;onCreated:(id:string)=>void;onCancel:()=>void}){
  const [storyId,setStoryId]=useState(""),[service,setService]=useState(""),[story,setStory]=useState(""),[query,setQuery]=useState(""),[external,setExternal]=useState(true),[busy,setBusy]=useState(false),[error,setError]=useState("");
  async function submit(e:FormEvent){e.preventDefault();setBusy(true);setError("");try{const result=await api<Summary>(token,"/v1/runs",{storyId,service,story:story.trim(),query:query.trim(),externalApprovalRequired:external});onCreated(result.id);}catch(e){setError(errorText(e));}finally{setBusy(false);}}
  return <section className="panel"><div className="panel-heading"><h2>Новая пользовательская история</h2><button onClick={onCancel}>Отмена</button></div><form className="form-grid" onSubmit={submit}>
    <div className="split"><label>ID истории<input required pattern="[A-Za-z0-9][A-Za-z0-9._-]{0,127}" value={storyId} onChange={e=>setStoryId(e.target.value)} placeholder="US-DEMO-001"/></label><label>Микросервис<input required pattern="[A-Za-z0-9][A-Za-z0-9._-]{0,127}" value={service} onChange={e=>setService(e.target.value)} placeholder="certificate-validation"/></label></div>
    <label>Текст истории<textarea required rows={5} maxLength={4000} value={story} onChange={e=>setStory(e.target.value)}/></label><label>Поисковый запрос к базе знаний<textarea required rows={2} maxLength={1000} value={query} onChange={e=>setQuery(e.target.value)}/></label>
    <label className="check"><input type="checkbox" checked={external} onChange={e=>setExternal(e.target.checked)}/> Необходимо внешнее согласование</label><p className="tiny muted">До начала работы проверьте наличие утверждённых источников знаний. Синхронизация со Сферой Задачи пока отсутствует.</p>
    {error&&<p role="alert" className="notice error">{error}</p>}<button className="primary" disabled={busy||!story.trim()||!query.trim()}>{busy?"Создание…":"Создать историю"}</button>
  </form></section>;
}
function RoleCards({me,onConsult}:{me:Identity;onConsult:()=>void}){
  return <div className="roles-grid">{me.roles.map(r=><article className="panel role-card" key={r.role}><div className="role-icon">◇</div><div><h3>{roleNames[r.role]??r.role}</h3><p className="tiny muted">Профиль: {r.profile}</p></div><p className="mono tiny wrap">Паспорт {r.contractSha256.slice(0,16)}…</p><p className="muted tiny">Роль настроена. Фактическое выполнение видно по истории.</p>{can(me,"consult:"+r.role)&&<button onClick={onConsult}>Открыть консультацию</button>}</article>)}</div>;
}
function RunTable({rows,me,onOpen}:{rows:RunRow[];me:Identity;onOpen:(id:string)=>void}){
  if(!rows.length)return <div className="empty"><h3>Историй нет</h3><p>В выбранном представлении нет записей.</p></div>;
  return <div className="table-scroll"><table><thead><tr><th>История / сервис</th><th>Состояние</th><th>Исполнитель</th><th>Обновлено</th><th>Редакция</th></tr></thead><tbody>{rows.map(row=><tr key={row.id}><td><button className="text-button" onClick={()=>onOpen(row.id)}>{row.storyId}</button><small>{row.service}</small></td><td><StatusPill status={row.status}/></td><td>{activeRole(me,row)}</td><td>{new Date(row.updatedAt).toLocaleString("ru-RU")}</td><td className="mono">{row.version}</td></tr>)}</tbody></table></div>;
}
function Process({me,details}:{me:Identity;details:Details}){
  const summary=details.summary;
  return <section className="panel"><h2>Ход выполнения</h2><p className="muted">Результаты выполнения заданий — черновики; человеческие решения отражены отдельно.</p><div className="stages">{(["DESIGN","IMPLEMENT","RELEASE"] as const).map(stage=><div key={stage}><h3>{stageNames[stage]}</h3>{me.steps.map((step,i)=>({step,i})).filter(x=>x.step.stage===stage).map(({step,i})=>{
    const draft=details.drafts.find(d=>d.stepId===step.id);
    const skipped=step.id==="architecture-review"&&!summary.architectureReviewRequired;
    const active=summary.step===i&&["RUNNING","READY","BLOCKED"].includes(summary.status);
    return <div className="timeline-row" key={step.id}><span className={"timeline-dot "+(draft?"done":active?"active":"")}/><div><strong>{stepNames[step.id]??step.id}</strong><small>{roleNames[step.role]}</small></div><span className="tiny muted">{skipped?"Не требуется":draft?((summary.graphVersion??0)>=3?(summary.approvalPhase==="REVIEW"&&summary.step===i?"Первичное ревью":summary.approvalPhase==="ARTIFACT"&&summary.step===i?"На согласовании":summary.step>i||summary.approvalPhase==="GATE"||summary.status==="COMPLETE"?"Передан после согласования":"Проверен; согласование см. в карточке"):"Черновик готов"):active?statusNames[summary.status]:"Не выполнено"}</span></div>;
  })}<div className="timeline-gate"><strong>Решение человека</strong><small>{details.decisions.some(d=>d.stage===stage&&d.decision==="APPROVE")?"Зафиксировано":"Не утверждено"}</small></div></div>)}</div></section>;
}
function Sources({details}:{details:Details}){
  return <section className="panel"><h2>Использованные знания</h2><p className="muted">Закреплённый пакет {details.summary.contextPackageId??"ещё не создан"}. Источники проверены сервером при загрузке страницы.</p>{details.sources.length===0&&<p className="muted">Пакет ещё не получен.</p>}{details.sources.map((s,i)=><details className="source-item" key={s.documentId+":"+s.revision+":"+i}><summary><strong>{s.title??s.documentId}</strong> · {s.revision}</summary><dl><dt>Документ</dt><dd>{s.documentId}</dd><dt>Источник</dt><dd className="wrap">{s.source}</dd><dt>Редакция источника</dt><dd>{s.sourceRevision}</dd><dt>Подтверждение</dt><dd>{s.approvalRef??"—"}</dd><dt>SHA-256</dt><dd className="mono wrap">{s.sha256}</dd></dl>{s.content&&<SafeMarkdown content={s.content}/>}</details>)}</section>;
}
function History({details}:{details:Details}){
  return <section className="panel"><h2>История и решения</h2><h3>Результаты всех попыток</h3><div className="table-scroll"><table><thead><tr><th>Попытка</th><th>Артефакт</th><th>Роль</th><th>Хеш</th></tr></thead><tbody>{details.history.map(d=><tr key={d.stepId+d.attempt}><td>{d.attempt}</td><td>{stepNames[d.stepId]??d.stepId}</td><td>{roleNames[d.role]}{d.validation&&<small>Проверка: {d.validation.status}</small>}</td><td className="mono" title={d.sha256}>{d.sha256.slice(0,16)}…</td></tr>)}</tbody></table></div><h3>Решения сотрудников</h3>{details.decisions.length===0&&<p className="muted">Решений пока нет.</p>}{details.decisions.map((d,i)=><article className="note" key={i}><div className="note-header"><strong>{d.actor}</strong><span>{d.decision}</span></div><p>{stageNames[d.stage]}</p><p className="plain">Основание: {d.evidenceRef??"—"}</p>{d.externalRef&&<p>Внешнее согласование: {d.externalRef}</p>}{d.feedback&&<p className="plain">{d.feedback}</p>}<p className="mono tiny wrap">{d.snapshotSha256}</p></article>)}</section>;
}
function RunView({token,me,id,onBack,initialTab="artifacts"}:{token:string;me:Identity;id:string;onBack:()=>void;initialTab?:string}){
  const [refresh,setRefresh]=useState(0),[tab,setTab]=useState(initialTab),[opError,setOpError]=useState(""),[busy,setBusy]=useState(false);
  const summary=usePoll<Summary>(token,"/v1/runs/"+id,refresh);
  const details=usePoll<Details>(token,"/v1/workspace/runs/"+id,refresh,8000);
  const sync=()=>setRefresh(x=>x+1);
  const s=summary.data;
  const d=details.data&&s&&details.data.summary.version===s.version?details.data:null;
  const runMe:Identity={...me,steps:d?.steps??me.steps,permissions:d?.workflowCurrent===false?me.permissions.filter(p=>p==="read"):me.permissions};
  async function operation(action:"retry"|"recover"){
    if(!s||!window.confirm(action==="recover"?"Подтверждаете, что прежний исполнитель остановлен?":"Повторить заблокированное задание?"))return;
    setBusy(true);setOpError("");try{await api(token,"/v1/runs/"+id+"/"+action,{expectedVersion:s.version});sync();}catch(e){setOpError(errorText(e));}finally{setBusy(false);}
  }
  const tabs=[["artifacts","Артефакты"],["process","Процесс"],["artifactApprovals","Согласования артефактов"],["approval","Утверждение этапа"],["evidence","Проверки"],["sources","Знания"],["history","История"]];
  return <><header className="page-heading"><div><button className="text-button muted" onClick={onBack}>← К списку историй</button><h1>{s?.storyId??"Пользовательская история"}</h1><p className="mono tiny wrap">{id}</p></div><div className="actions"><button onClick={()=>setTab("sources")}>Знания задачи</button><button onClick={sync}>Обновить</button></div></header>
    {summary.error&&<p className="notice error" role="alert">{summary.error}</p>}{s&&<section className="panel run-header"><div className="panel-heading"><StatusPill status={s.status}/><span className="muted">Редакция {s.version} · {s.attempts} попыток</span></div><div className="stagebar">{(["DESIGN","IMPLEMENT","RELEASE"] as const).map(stage=><div className={s.stage===stage?"current":""} key={stage}>{stageNames[stage]}</div>)}</div>
    {d&&<p className="plain">{d.story}</p>}<p className="muted">{s.status==="RUNNING"||s.status==="READY"?"Текущий исполнитель: "+activeRole(runMe,s):s.status==="BLOCKED"?"Остановлено на шаге: "+(stepNames[runMe.steps[s.step]?.id]??"—")+" · "+(s.failure??""):s.status==="WAITING_HUMAN"?(s.approvalPhase==="STORY"?"Согласование пользовательской истории":s.approvalPhase==="REVIEW"?"Первичное ревью постановки человеком-аналитиком":s.approvalPhase==="ARTIFACT"?"На согласовании: "+(stepNames[runMe.steps[s.step]?.id]??"артефакт"):"Требуется утверждение этапа"):s.status==="COMPLETE"?"Процесс завершён; не означает фактической поставки.":s.failure??""}</p>
    {d?.workflowCurrent!==false&&s.graphVersion!==1&&can(runMe,"operate")&&s.status==="BLOCKED"&&<button disabled={busy} onClick={()=>void operation("retry")}>Разрешить повтор</button>}{d?.workflowCurrent!==false&&s.graphVersion!==1&&can(runMe,"operate")&&s.status==="RUNNING"&&<button disabled={busy} onClick={()=>void operation("recover")}>Восстановить после прерывания</button>}{opError&&<p className="notice error">{opError}</p>}</section>}
    {(s?.graphVersion??0)>=3&&s&&s.status==="WAITING_HUMAN"&&s.approvalPhase!=="GATE"&&<div className="notice"><strong>{s.approvalPhase==="REVIEW"?"Ожидается первичное ревью постановки.":"Ожидается индивидуальное согласование."}</strong> Зависимые задания не запускаются до утверждения. <button onClick={()=>setTab(s.approvalPhase==="REVIEW"?"artifacts":"artifactApprovals")}>{s.approvalPhase==="REVIEW"?"Открыть постановку":"Открыть задачи согласования"}</button></div>}
    {d?.workflowCurrent===false&&<p className="notice">Историческая редакция процесса. Просмотр доступен, повтор, доработка и согласование запрещены; новый запуск выполняется по новой версии.</p>}
    <nav className="tabs" aria-label="Разделы истории">{tabs.map(([key,title])=><button aria-pressed={tab===key} className={tab===key?"selected":""} key={key} onClick={()=>setTab(key)}>{title}</button>)}</nav>
    {details.error?<section className="panel notice error" role="alert"><h3>Содержимое недоступно</h3><p>{details.error}</p><p>Метаданные процесса остаются доступны. Старые материалы не показываются при отказе проверки знаний.</p></section>:!d?<section className="panel empty" role="status">Получение согласованной редакции материалов…</section>:
      tab==="artifacts"?<Artifacts token={token} me={runMe} details={d} onChanged={sync}/>:tab==="process"?<Process me={runMe} details={d}/>:tab==="artifactApprovals"?<RunApprovals token={token} me={runMe} details={d} onChanged={sync}/>:tab==="approval"?<Approval key={d.summary.version} token={token} me={runMe} details={d} onChanged={sync}/>:tab==="evidence"?<Evidence key={d.summary.version} token={token} details={d}/>:tab==="sources"?<Sources details={d}/>:<History details={d}/>}
  </>;
}
function Workspace({session,onLogout}:{session:Session;onLogout:()=>void}){
  const {token,me}=session;
  const [screen,setScreen]=useState<Screen>("dashboard"),[selected,setSelected]=useState<string|null>(null),[create,setCreate]=useState(false),[filter,setFilter]=useState<Status|"ALL">("ALL"),[offset,setOffset]=useState(0),[refresh,setRefresh]=useState(0);
  const query=screen==="inbox"?"WAITING_HUMAN":filter;
  const page=usePoll<Page>(token,"/v1/workspace/runs?status="+query+"&offset="+offset,refresh);
  const count=(key:Status)=>page.data?.counts[key]??(page.data?0:null);
  const [openingTab,setOpeningTab]=useState<string|undefined>(undefined);
  const open=(id:string,tab?:string)=>{setOpeningTab(tab);setSelected(id);setCreate(false);};
  function go(next:Screen){setScreen(next);setSelected(null);setCreate(false);setFilter("ALL");setOffset(0);}
  return <div className="shell"><aside className="sidebar"><div className="brand"><div className="brand-mark">SDD</div><div><strong>Team Workspace</strong><small>Инженерная команда</small></div></div><div className="sidebar-label">РАБОЧЕЕ ПРОСТРАНСТВО</div>
    <nav>{(Object.keys(nav) as Screen[]).map(key=><button className={screen===key?"nav-active":""} onClick={()=>go(key)} key={key}><span className="nav-icon">{icons[key]}</span>{nav[key]}</button>)}</nav>
    <div className="sidebar-footer"><p>Локальный пилот</p><small>Сфера Код / Сфера Задачи:<br/>интеграции ещё не подключены</small></div></aside>
    <div className="workspace"><header className="topbar"><span className="muted">{nav[screen]}{selected?" / История":""}</span><div className="identity"><span className="scope">{me.scope}</span><strong>{me.id}</strong><button onClick={onLogout}>Выйти</button></div></header>
    <main>
      {!me.workerEnabled&&<p className="notice">Автоматический исполнитель отключён настройкой сервера. Новые истории останутся в очереди до разрешённого запуска.</p>}
      {selected?<RunView key={selected} token={token} me={me} id={selected} initialTab={openingTab??(screen==="inbox"?"artifactApprovals":"artifacts")} onBack={()=>{setSelected(null);setRefresh(x=>x+1);}}/>:
       screen==="processes"?<Suspense fallback={<p>Загрузка редактора BPMN…</p>}><ProcessWorkspace token={token}/></Suspense>:screen==="knowledge"?<KnowledgeWorkspace token={token} me={me}/>:screen==="approvalSettings"?<ApprovalSettings token={token} me={me}/>:screen==="consult"?<Consultation token={token} me={me}/>:screen==="agents"?<><header className="page-heading"><div><span className="eyebrow">Команда</span><h1>Цифровые роли</h1><p>Ролевые паспорта и назначенные профили моделей.</p></div></header><RoleCards me={me} onConsult={()=>go("consult")}/></>:
       <><header className="page-heading"><div><span className="eyebrow">Инженерное производство · {me.scope}</span><h1>{nav[screen]}</h1><p>{screen==="inbox"?"Истории, ожидающие человеческого решения. Полномочия проверяются при открытии.":"Состояние процессов и результаты цифровых двойников."}</p></div><div className="actions"><button onClick={()=>setRefresh(x=>x+1)}>Обновить</button>{can(me,"create")&&<button className="primary" onClick={()=>setCreate(true)}>+ Новая история</button>}</div></header>
       {screen==="inbox"&&!create&&<ApprovalInbox token={token} onOpen={open}/>}
       {create?<CreateRun token={token} onCreated={open} onCancel={()=>setCreate(false)}/>:<>
       {screen==="dashboard"&&<div className="metrics">{([["В работе","RUNNING"],["В очереди","READY"],["На согласовании","WAITING_HUMAN"],["Заблокировано","BLOCKED"]] as const).map(([label,key])=><button className="panel metric" key={key} onClick={()=>{setScreen(key==="WAITING_HUMAN"?"inbox":"stories");setFilter(key);setOffset(0);}}><span>{label}</span><strong>{count(key)??"—"}</strong><small>Истории команды</small></button>)}</div>}
       <section className="panel list-panel"><div className="panel-heading"><h2>{screen==="inbox"?"Очередь согласований":"Пользовательские истории"}</h2>{screen!=="inbox"&&<label className="filter-label">Состояние<select value={filter} onChange={e=>{setFilter(e.target.value as Status|"ALL");setOffset(0);}}><option value="ALL">Все</option>{Object.entries(statusNames).map(([key,label])=><option value={key} key={key}>{label}</option>)}</select></label>}</div>
       {page.error?<p className="notice error" role="alert">{page.error}</p>:page.data?<><RunTable rows={page.data.rows} me={me} onOpen={open}/><div className="pagination"><button disabled={offset===0} onClick={()=>setOffset(x=>Math.max(0,x-30))}>Назад</button><span>Страница {offset/30+1}</span><button disabled={!page.data.hasNext} onClick={()=>setOffset(x=>x+30)}>Далее</button></div></>:<p role="status" className="muted">Загрузка списка…</p>}</section>
       {screen==="dashboard"&&<><div className="section-title"><h2>Цифровые роли</h2><button onClick={()=>go("agents")}>Все роли</button></div><RoleCards me={me} onConsult={()=>go("consult")}/></>}
       </>}</>}
    </main></div></div>;
}
function App(){const [session,setSession]=useState<Session|null>(null);if(!session)return <Login onLogin={setSession}/>;return session.me.processMode==="BPMN"?<Suspense fallback={<p>Загрузка Team Workspace…</p>}><TeamProcessShell token={session.token} identity={session.me} onLogout={()=>setSession(null)}/></Suspense>:<Workspace session={session} onLogout={()=>setSession(null)}/>;}
const root=document.getElementById("root");
if(!root)throw new Error("Missing root");
const identify=(token:string)=>api<Identity>(token,"/v1/workspace/me");
createRoot(root).render(
 <KeycloakLogin pilot={<App/>} identify={identify}>
   {(token,me,onLogout)=>me.processMode==="BPMN"?
    <Suspense fallback={<p>Загрузка…</p>}><TeamProcessShell token={token} identity={me} onLogout={onLogout}/></Suspense>:
    <Workspace session={{token,me}} onLogout={onLogout}/>}
 </KeycloakLogin>);
