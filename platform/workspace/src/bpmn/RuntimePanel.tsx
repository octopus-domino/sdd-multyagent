import {LiveInference} from "./LiveInference";
import {Decisions,Explain} from "./EngineeringBoard";
import {ReworkControl} from "./ReworkControl";
import {retrySummary,preflightGuidance} from "./retry-guidance";
import ProductNetwork from "./ProductNetwork";
import {GitHandoff,type SignedPacket} from "./GitHandoff";
import {AttemptHistory} from "./AttemptHistory";
import {effectsOf} from "./service-recovery";
import {ServiceRecovery} from "./ServiceRecovery";
import {DecisionHistory} from "./DecisionHistory";
import {ValidationFailures} from "./ValidationFailures";
import {reviewTargets} from "./project-graph";
import {GraphProvider,Revision as GraphRevision} from "./GraphReader";
import ProcessPreview from "./ProcessPreview";
import {IntegrationChecks} from "./IntegrationChecks";
import {ProjectSummary} from "./ProjectSummary";
import {RunDocuments} from "./RunDocuments";
import {budgetPause} from "./story-context";
import {CoveragePanel,Retrospective} from "./DeliveryPanel";
import {StoryContextPanel,artifactStates} from "./StoryContextPanel";
import {RunNavigation,RunHistory,WorkHeading,type Section} from "./RunNavigation";
import {storyText} from "./runtime-work";
import {ReworkTable} from "./ReworkTable";
import {RunPassport,Tokens} from "./RunPassport";
import type {Revision} from "./project-api";
import {useEffect,useRef,useState} from "react";
import {ApiFailure,errorText} from "../api";
import {listDrafts,type AuthoringConnection,type ServerDraft} from "./authoring-api";
import * as R from "./runtime-api";
import {RunProgress,RuntimeRoute,workLabel,actorLabel,opLabel} from "./RuntimeRoute";
import {decisionModel,failureMessage,patchRejected} from "./decision-model";
import {ReviewWorkspace} from "./ReviewWorkspace";
import {ArtifactDocument,ArtifactDocumentEditor} from "./ArtifactDocument";
import {OpenSpecPreview} from "./OpenSpecPreview";
import {artifactIssue,parseArtifact,validFeedback} from "./artifact-document";
import {ArtifactDiff,FeedbackEditor,FeedbackView,ApprovalPlanView} from "./ArtifactReview";
import {MigrationPanel} from "./MigrationPanel";
import {StageDecisions,TeamOpinions,StoredOpinion,TwinConsultation,AgentExchange,CollectiveResults} from "./TeamReviewPanel";
import {activeConsultation,splitWork,uniqueWork} from "./runtime-work";
const states:Record<string,string>={ACTIVE:"Выполняется",ENDED:"Завершён (не равно выпуску)",CANCELLED:"Отменён",PENDING:"Ожидает",CLAIMED:"Вызов начат",COMPLETE:"Завершено",UNKNOWN:"Исход неизвестен"};
const opName=opLabel;
export default function RuntimePanel({connection,onClose,passport}:{passport?:Revision;connection:AuthoringConnection;onClose:()=>void}){
 const [diagram,setDiagram]=useState<R.Publication|null>(null);
 const [identity,setIdentity]=useState<R.Identity|null>(null),[drafts,setDrafts]=useState<ServerDraft[]>([]),[pubs,setPubs]=useState<R.Publication[]>([]),[runs,setRuns]=useState<R.Instance[]>([]);
 const [projects,setProjects]=useState<R.Project[]>([]),[project,setProject]=useState(passport?.settings.kaneo.projectId??""),[page,setPage]=useState(1),[stories,setStories]=useState<R.StoryPage|null>(null),[story,setStory]=useState(""),[publication,setPublication]=useState(passport?.settings.publicationId??"");
 const [active,setActive]=useState<R.Detail|null>(null),[error,setError]=useState(""),[busy,setBusy]=useState(false),[notes,setNotes]=useState<Record<string,{artifact:string;decision:string;feedback:string}>>({});
 const started=useRef<{publication:string;story:string;id:string}|null>(null);
 const [editing,setEditing]=useState<Record<string,boolean>>({});
 const [consultBusy,setConsultBusy]=useState(false);
 const [section,setSection]=useState<Section>("work");
 const [listing,setListing]=useState(true);
 const [selected,selectHistory]=useState<string>();
 const lastSection=useRef<Section>("work");
 const top=useRef<HTMLElement>(null);
 function go(next:Section){
  if(next==="tech"&&section!=="tech")lastSection.current=section;
  setSection(next==="tech"&&section==="tech"?lastSection.current:next);
  requestAnimationFrame(()=>top.current?.scrollIntoView({block:"start"}));
 }
 const workGroups=splitWork(active?.work??[]);
 const [signed,setSigned]=useState<{key:string;packet:SignedPacket}>();
 const [topic,setTopic]=useState<{task:string;text:string}>();
 const waitingForUser=workGroups.current.length>0&&workGroups.current.some(w=>w.kind==="HUMAN"&&w.state==="PENDING"&&w.assignee===identity?.id);
 const consultation=activeConsultation(active?.work??[],active?.route,identity?.id);
 const edit=identity?.permissions.includes("process:edit")??false;
 async function refresh(){setBusy(true);setError("");try{
  const [actor,p,r,d]=await Promise.all([R.me(connection.token),R.publications(connection),R.instances(connection),listDrafts(connection)]);
  setIdentity(actor);setPubs(p);setRuns(r);setDrafts(d);
  if(actor.permissions.includes("process:edit"))setProjects(await R.projects(connection));
  if(active)setActive(await R.detail(connection,active.instance.id));
 }catch(e){setError(errorText(e));}finally{setBusy(false);}}
 useEffect(()=>{void refresh();},[]);
 const hasClaim=active?.work.some(w=>w.state==="CLAIMED");
 const [pollFailed,setPollFailed]=useState(false);
 const activeId=active?.instance.id,activeState=active?.instance.state;
 useEffect(()=>{
  setPollFailed(false);
  if(listing||!activeId||activeState!=="ACTIVE"||busy||(waitingForUser&&!consultBusy&&!hasClaim))return;
  let live=true,inFlight=false;
  const timer=window.setInterval(()=>{
   if(inFlight||document.hidden)return;inFlight=true;
   void R.detail(connection,activeId).then(row=>{if(live){setPollFailed(false);
    if(consultBusy){setActive(old=>old?.instance.id===activeId&&old.passport&&row.passport?
     {...old,passport:{...old.passport,live:row.passport.live,usage:row.passport.usage}}:old);return;}
    setActive(row);setRuns(old=>[row.instance,...old.filter(x=>x.id!==row.instance.id)]);}}).catch(()=>{if(live)setPollFailed(true);}).finally(()=>{inFlight=false;});
  },5000);
  return()=>{live=false;window.clearInterval(timer);};
 },[listing,connection.token,connection.team.id,activeId,activeState,busy,consultBusy,waitingForUser,hasClaim]);
 useEffect(()=>{if(!project){setStories(null);setStory("");return;}let live=true;setStories(null);setStory("");void R.stories(connection,project,page).then(x=>{if(live)setStories(x);}).catch(e=>{if(live)setError(errorText(e));});return()=>{live=false;};},[project,page]);
 const draftName=(id:string)=>drafts.find(x=>x.id===id)?.name??"Сохранённая редакция";
 async function action(fn:()=>Promise<R.Detail>,inline=false){setBusy(true);setError("");try{const row=await fn();
 if(row.instance.id!==activeId){selectHistory(undefined);go("work");}
 setListing(false);setActive(row);setRuns(old=>[row.instance,...old.filter(x=>x.id!==row.instance.id)]);setNotes({});setEditing({});setConsultBusy(false);}catch(e){if(inline)throw e;
 const cause=e instanceof ApiFailure?preflightGuidance(e.code):"";
 setError(cause?cause+" Задание не запущено, счётчик попыток не изменён.":errorText(e));}finally{setBusy(false);}}
 function focusWork(id:string){
  const past=workGroups.history.some(w=>w.taskId===id);
  if(past)selectHistory(id);
  go(past?"history":"work");
  requestAnimationFrame(()=>requestAnimationFrame(()=>document.getElementById("work-"+id)?.scrollIntoView({block:"start"})));
 }
 function startRun(){if(!publication||!story||busy)return;const old=started.current,id=old?.publication===publication&&old.story===story?old.id:crypto.randomUUID();started.current={publication,story,id};void action(()=>R.start(connection,id,publication,story,passport));}
 const storyBody=storyText(active?.work??[]);
 const projectName=active?.project?.snapshot.settings.name??connection.team.name;
 const title=active?.instance.storyTitle||storyBody.split("\n")[0]||projectName;
 const historical=section==="history"?workGroups.history.filter(w=>w.taskId===selected):[];
 const latest=workGroups.history.at(-1);
 return <section ref={top} className="runtime-panel run-space" data-section={section}>
 <header className="run-top">
  <nav aria-label="Навигация по задачам" className="run-crumb">
   <button onClick={onClose} disabled={busy||consultBusy}>{passport?"Проекты":"Команды"}</button>
   <span aria-hidden="true">/</span>
   {listing?<strong>{connection.team.name}</strong>:<>
    <button disabled={busy||consultBusy} onClick={()=>setListing(true)}>Запуски команды</button>
    <span aria-hidden="true">/</span><strong>{projectName}</strong>
   </>}
  </nav>
  {diagram&&<ProcessPreview connection={connection} source={{publication:diagram}} execution={active?.publication.id===diagram.id?active:undefined} onClose={()=>setDiagram(null)}/>}
  <div className="actions">{!listing&&active&&<button onClick={()=>setDiagram(active.publication)}>Схема BPMN</button>}
  <button disabled={busy||consultBusy} onClick={()=>void refresh()}>Обновить</button></div>
 </header>
 {error&&<p role="alert" className="notice error">{error}</p>}
 {listing&&<>
 <h1>Запуски команды</h1>
 {edit&&<details className="panel new-run" open={!!passport||runs.length===0}>
  <summary>{passport?"Запустить историю · "+passport.settings.name:"Новый запуск"}</summary>
  <p className="muted">Диагностика только читает Kaneo. Продуктовый пилот изменяет задачи и публикует результаты в тестовом репозитории.</p>
  {!passport&&identity?.permissions.includes("projects:manage")&&<p className="notice">Здесь используется базовая конфигурация стенда. Для запуска по сохранённому паспорту выберите «Проекты» → «Запустить историю».</p>}<div className="runtime-fields">
  <label>Процесс<select value={publication} disabled={busy||!!passport} onChange={e=>setPublication(e.target.value)}><option value="">Выберите редакцию</option>{pubs.map(p=><option key={p.id} value={p.id}>{draftName(p.draftId)} · ред. {p.draftVersion} · {p.profile.startsWith("PRODUCT_")?"продуктовый пилот":"диагностика"}</option>)}</select></label>
  <label>Проект Kaneo<select value={project} disabled={busy||!!passport} onChange={e=>{setPage(1);setProject(e.target.value);}}><option value="">Выберите проект</option>{projects.map(p=><option key={p.id} value={p.id}>{p.name}</option>)}</select></label>
  <label>История / задача<select value={story} disabled={busy||!stories} onChange={e=>setStory(e.target.value)}><option value="">Выберите историю</option>{stories?.rows.map(s=><option key={s.id} value={s.id}>{s.title}</option>)}</select></label>
  {stories&&<div className="actions"><button disabled={page<=1||busy} onClick={()=>setPage(x=>x-1)}>←</button><small>{page} / {Math.max(1,stories.totalPages)}</small><button disabled={page>=stories.totalPages||busy} onClick={()=>setPage(x=>x+1)}>→</button></div>}
  <button className="primary" disabled={busy||!publication||!story||!project||!stories?.rows.some(s=>s.id===story)} onClick={startRun}>Запустить выбранный процесс</button>
 </div>{pubs.length===0&&<p className="muted">Сначала проверьте допуск и опубликуйте сохранённую схему.</p>}</details>}
 <div className="run-list">{!runs.length?<p className="muted">{busy?"Загружаем запуски…":"У команды пока нет запусков."}</p>:runs.map(row=>{
  const name=row.storyTitle??stories?.rows.find(s=>s.id===row.storyId)?.title??draftName(pubs.find(p=>p.id===row.publicationId)?.draftId??"");
  return <button key={row.id} className="runtime-run" disabled={busy||consultBusy} onClick={()=>{
   if(activeId===row.id){setListing(false);go("work");void refresh();}
   else void action(()=>R.detail(connection,row.id));
  }}>
   <strong>{row.id===activeId?title:name}</strong>
   <small>{new Date(row.updatedAt).toLocaleString("ru-RU")}</small>
   <span>{row.state==="ENDED"?"Завершён":states[row.state]} →</span>
  </button>;
 })}</div>
 </>}
 {active&&<div className="run-view" hidden={listing} key={active.instance.id}>
 <h1>{title}</h1>
 <RunNavigation detail={active} section={section} go={go}/>
 {active.passport&&["work","usage","memory"].includes(section)&&<LiveInference data={active.passport} stale={pollFailed}/>}
 {section==="graph"&&identity&&!listing&&<ProductNetwork connection={connection} id={active.instance.id} actor={identity}/>}
 <GraphProvider actor={identity?.id} review={()=>go("work")} detail={active} show={section==="map"} go={()=>go("map")}>
 <div hidden={section!=="documents"} className="run-docs">
  {!active.artifacts?.length&&<p className="panel">Документы появятся после подготовки первой редакции.</p>}
 {section==="documents"&&<CoveragePanel key={active.instance.id} detail={active}/>}
 {section==="documents"&&<Explain work={active.work.filter(w=>["AGENT","HUMAN"].includes(w.kind)||["sandbox.test","artifact.validate","artifact.accept","stage.register"].includes(w.operation))}/>}
 <RunDocuments key={active.instance.id+"-docs"} detail={active} connection={connection} editable={edit}/>
  {active.work.filter(w=>w.operation==="sandbox.test"&&w.state==="COMPLETE").slice(-1).map(w=>{
    const report=w.result._sdd as Record<string,unknown>|undefined;
    if(!report?.browserSuite)return null;
    const passed=w.result.verdict==="PASS"&&Array.isArray(report.verifiedWidths)&&Array.isArray(report.verifiedCases);
    return <article className="panel" key={w.taskId}>
      <h3>Проверка интерфейса · Chromium</h3>
      {passed?<><p>Все сценарии пройдены на ширине {(report.verifiedWidths as number[]).join(" и ")} пикселей.</p>
        <p>{(report.verifiedCases as string[]).join(", ")}</p></>:<p>Проверка сборки и интерфейса не подтверждена. Проверьте результат Sandbox.</p>}
      <small>Коммит {String(report.commitSha).slice(0,12)} · квитанция {String(w.result.receipt)}</small>
    </article>;
  })}
  <details><summary>Снимок OpenSpec для разработки</summary>
   {active.publication.profile.startsWith("PRODUCT_")&&<section className="panel openspec-panel"><div className="panel-heading"><div><span className="eyebrow">OpenSpec · спецификация изменения</span><h3>Согласованная спецификация продукта</h3></div></div>{(()=>{const checkout=active.work.find(w=>w.operation==="git.checkout"&&w.state==="COMPLETE");const meta=checkout?.result._sdd as Record<string,unknown>|undefined;return typeof meta?.openSpecPath==="string"&&/^https:\/\/github\.com\/[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+\/tree\/[a-f0-9]{40}\/openspec\/changes\/calc-[a-f0-9-]+\/$/.test(meta.openSpecPath)?<><p>Проектирование принято; OpenSpec сохранён в точном коммите до разработки.</p><a href={meta.openSpecPath} target="_blank" rel="noreferrer">Открыть proposal, spec, design и tasks в GitHub ↗</a>{typeof meta.openSpecValidation==="object"&&meta.openSpecValidation!==null&&<p className="tiny">Структурная проверка: {String((meta.openSpecValidation as Record<string,unknown>).status)} · официальный OpenSpec {String((meta.openSpecValidation as Record<string,unknown>).version)}</p>}<p className="tiny muted">Активное изменение. Архивирование не выполняется до отдельного подтверждения выпуска.</p></>:<p className="muted">OpenSpec обновляется после каждого завершённого этапа. Перед разработкой проверенный комплект будет закреплён в ветке кода.</p>;})()}</section>}
  </details>
 </div>
 <div hidden={section!=="passport"}>
 {active.passport&&<Decisions key={active.instance.id} c={connection} detail={active}/>}
 <RunPassport canManage={edit&&identity?.permissions.includes("projects:manage")} key={active.instance.id+(active.passport?.checkpoint??"")} detail={active} connection={connection} editable={edit} busy={busy||consultBusy} onUpdated={row=>setActive(old=>old?.instance.id===row.instance.id?row:old)}/>
 {active.project&&identity?.permissions.includes("projects:manage")&&<details className="panel"><summary>Подключения и интеграции · версия этого запуска</summary><IntegrationChecks c={connection} target={{runId:active.instance.id}} settings={active.project.snapshot.settings}/></details>}
 </div>
 {section==="usage"&&active.passport&&<section className="panel run-passport">
  <Tokens rows={active.passport.usage}/>
  <Retrospective detail={active}/>
  <ReworkTable detail={active}/>
  <StoryContextPanel detail={active} usage/>
 </section>}
 {section==="decisions"&&<DecisionHistory detail={active}/>}
 {section==="memory"&&active.passport&&<section className="panel run-passport">
  <div className="panel-heading"><h3>Общая память запуска</h3><button onClick={()=>{go("passport");requestAnimationFrame(()=>document.getElementById("run-memory")?.scrollIntoView({block:"start"}));}}>Настройки памяти</button></div>
  <Retrospective detail={active}/>
  <ReworkTable detail={active}/>
  {active.passport.policy.contextMode==="LEGACY"?<p>Общая память выключена.</p>:<StoryContextPanel detail={active}/>}
 </section>}
 {section==="tech"&&<section className="panel run-debug">
  <h2>Технические данные</h2>
  <p>Задача Kaneo · <code>{active.instance.storyId}</code></p>
  <p>Ветка документов · <code>sdd-docs/{active.instance.id}</code></p>
  {active.project&&<details><summary>Версии проекта и подключения</summary>
   <ProjectSummary settings={active.project.snapshot.settings}/>
   <p>SHA-256 · {active.project.sha256}</p>
   <p>Платформа при старте · {active.project.snapshot.platformCommit}</p>
  </details>}
  {active.passport&&<details><summary>Данные паспорта запуска</summary><pre>{JSON.stringify(active.passport,null,2)}</pre></details>}
  <MigrationPanel key={active.instance.id+"|"+active.publication.id} connection={connection} detail={active} editable={edit} onMigrated={row=>{setActive(row);setRuns(old=>[row.instance,...old.filter(x=>x.id!==row.instance.id)]);setPubs(old=>[row.publication,...old.filter(x=>x.id!==row.publication.id)]);setNotes({});setEditing({});setError("");}}/>
  <RuntimeRoute detail={{...active,work:uniqueWork(active.work)}} onFocus={focusWork}/>
   {!!active.artifacts?.length&&<details><summary>Редакции артефактов ({active.artifacts.length})</summary>{active.artifacts.map(a=><div key={a.revision.id} className="runtime-work"><strong>{a.revision.type} · ред. {a.revision.version}</strong><p>{({DRAFT:"Черновик",VALIDATED:"Проверено",VALIDATION_FAILED:"Ошибка проверки",AWAITING_APPROVALS:"Согласование",ACCEPTED:"Принято",PUBLISHED:"Этап завершён",REWORK:"На доработку",REJECTED:"Отклонено",SUPERSEDED:"Заменено",STALE:"Устарели зависимости"} as Record<string,string>)[a.status]??a.status}</p><small>{a.revision.author} · {a.revision.sha256.slice(0,12)}</small><details><summary>Решения и закреплённые зависимости</summary><pre>{JSON.stringify(a.controls,null,2)}</pre></details></div>)}</details>}
   <details><summary>Технические доказательства</summary><p>Экземпляр Flowable: <code>{active.instance.engineId}</code></p><p>Редакция: <code>{active.publication.sourceSha256}</code></p>{active.work.map(w=><p key={w.taskId}>{opName(w.operation)} · <code>{w.inputSha256}</code></p>)}</details>
  <h3>Данные заданий</h3>
  {[...workGroups.current,...workGroups.history.slice().reverse()].map(w=><details key={w.taskId}>
   <summary>{opName(w.operation)} · {w.taskId}</summary>
   <pre>{JSON.stringify(w,null,2)}</pre>
  </details>)}
  {edit&&active.instance.state==="ACTIVE"&&<button disabled={busy||consultBusy||active.work.some(w=>w.state==="CLAIMED"||w.state==="UNKNOWN")} onClick={()=>{if(window.confirm("Отменить экземпляр? Уже совершённые внешние операции не откатываются автоматически."))void action(()=>R.cancel(connection,active.instance.id));}}>Отменить запуск</button>}
 </section>}
 {section==="history"&&<section className="panel">
   <StageDecisions work={active.work}/>
   {active.route?.steps.some(s=>s.operation==="agent.review"||s.operation==="collective.review")&&<AgentExchange work={uniqueWork(active.work)} onFocus={focusWork}/>}
  <RunHistory detail={active} rows={workGroups.history} selected={selected} onSelect={focusWork}/>
 </section>}
 <div hidden={section!=="work"}><RunProgress detail={active}/></div>
 <div className="run-outcome" hidden={section!=="work"}>
  {active.instance.state==="CANCELLED"&&<p className="panel">Запуск отменён.</p>}
   {active.instance.state==="ENDED"&&active.publication.profile.startsWith("PRODUCT_")&&<p className="notice">{active.work.some(w=>w.operation==="product.ready"&&w.state==="COMPLETE"&&w.result.verdict==="READY")?"Комплект готов к подготовке выпуска. Это не промышленный выпуск.":"Процесс остановлен без подтверждения готовности."}</p>}
  {active.instance.state==="ENDED"&&!active.publication.profile.startsWith("PRODUCT_")&&<p>Процесс завершён.</p>}
  {!workGroups.current.length&&active.instance.state==="ACTIVE"&&<p role="status">Ожидаем следующего задания…</p>}
 </div>
 {[...workGroups.current,...historical].map(w=>{const form=notes[w.taskId]??{artifact:typeof w.inputs.artifact==="string"?w.inputs.artifact:"",decision:"",feedback:""};const update=(field:"artifact"|"decision"|"feedback",value:string)=>setNotes(old=>({...old,[w.taskId]:{...form,[field]:value}}));const review=w.operation==="human.review",decide=w.operation==="human.decide",diagnostic=w.operation==="human.work";const step=active.route?.steps.find(s=>s.id===w.activityId);
    const currentRaw=typeof w.inputs.artifact==="string"?form.artifact:typeof w.result.artifact==="string"?w.result.artifact:"";
    const originalRaw=typeof w.inputs.artifact==="string"?w.inputs.artifact:"";
    const oldPeer=edit&&identity?.permissions.includes("projects:manage")&&decide&&w.state==="PENDING"&&
      step?.role==="peer"&&!step.externalApproval&&!w.result.handoff&&
      ["code","developer-review","pr-review"].includes(step.artifactType);
    const inlineReview=w.state==="PENDING"&&w.kind==="HUMAN"&&identity?.id===w.assignee&&(review||decide)&&
        !!parseArtifact(originalRaw)&&parseArtifact(originalRaw)?.stepId===step?.artifactType;
    const gateKey=active.instance.id+"|"+w.taskId+"|"+w.inputSha256;
    const reviewed=(w.result._sdd as {externalApproval?:{reference:string;issued:number};ciAttestation?:{proof?:{head:string}}}|undefined);
    const signedOnly=!!step?.externalApproval||!!w.result.handoff;
    const signedPacket=signed?.key===gateKey&&signed.packet.artifact===originalRaw?signed.packet:undefined;
    const canEditReview=review||!!active.route?.steps.some(s=>s.operation==="approval.plan"&&s.artifactType===step?.artifactType);
    const teamReview=!!step?.collectivePolicy||!!active.route?.steps.some(s=>s.operation==="agent.review")&&step?.artifactType==="requirements";
    const policy=step?.collectivePolicy;
    const pending=!!policy&&decisionModel(active.work,originalRaw,step!.artifactType,policy).groups.length>0;
    const index=active.work.findIndex(row=>row.taskId===w.taskId);
    const priorDecision=active.work.slice(0,index<0?active.work.length:index).filter(row=>{
      const meta=row.result._sdd as Record<string,unknown>|undefined;
      return row.state==="COMPLETE"&&(row.operation==="human.decide"||row.operation==="human.review")&&
        row.actor===w.assignee&&row.result.decision==="APPROVE"&&meta?.artifactType===step?.artifactType&&meta?.role===step?.role;
    }).at(-1);
    const priorApprovedRaw=priorDecision?.operation==="human.review"?priorDecision.result.artifact:priorDecision?.inputs.artifact;
    const previousApproved=typeof priorApprovedRaw==="string"&&priorApprovedRaw!==originalRaw?priorApprovedRaw:undefined;
    const validationRow=active.work.slice(0,index<0?active.work.length:index+1).filter(row=>row.operation==="artifact.validate"&&row.state==="COMPLETE"&&
       row.inputs.artifact===originalRaw&&active.route?.steps.find(s=>s.id===row.activityId)?.artifactType===step?.artifactType).at(-1);
    const revision=active.artifacts?.filter(a=>a.revision.type===step?.artifactType&&a.revision.sha256===(validationRow?.result._sdd as Record<string,unknown>|undefined)?.artifactSha256).at(-1)?.revision.version;
    const receipt=(validationRow?.result._sdd as Record<string,unknown>|undefined)?.receipt as {receiptId?:string;artifactSha256?:string;status?:string;checks?:{ruleId?:string;status?:string;location?:string;message?:string}[]}|undefined;
    const retries=active.validationRetries?.[w.taskId]??[];
    const latest=retries.at(-1);
    const report=latest&&latest.artifactSha256===receipt?.artifactSha256?latest:receipt;
    const lastPatch=active.work.slice(0,index<0?active.work.length:index+1).filter(row=>["agent.rework","agent.integrate","collective.integrate"].includes(row.operation)&&row.state==="COMPLETE"&&active.route?.steps.find(s=>s.id===row.activityId)?.artifactType===step?.artifactType).at(-1);
    const oldRaw=typeof lastPatch?.inputs.previousRevision==="string"?lastPatch.inputs.previousRevision:typeof lastPatch?.inputs.artifact==="string"?lastPatch.inputs.artifact:undefined;
    const planRow=active.work.slice(0,index<0?active.work.length:index+1).filter(row=>row.operation==="approval.plan"&&row.state==="COMPLETE"&&active.route?.steps.find(s=>s.id===row.activityId)?.artifactType===step?.artifactType).at(-1);
    const planMeta=planRow?.result._sdd as Record<string,unknown>|undefined;
    const slotIssue=effectsOf(w).filter(e=>e.phase==="ASSEMBLY").at(-1)?.reference;
    const recovery=active.recovery?.[w.taskId];
    const status=active.agentStatus?.[w.taskId];
    const counts=status?.counts;
    const limit=status?.maxAttempts??3;
    const exhausted=status?.status==="RETRY_EXHAUSTED";
    const rejected=w.kind==="AGENT"&&(status?.status==="RESPONSE_REJECTED"||patchRejected(w.failureCode));
    const retryAllowed=status?.canRetry??((w.attempts??0)<limit);
    const labels:Record<string,string>={CORRECTION_PENDING:"Ожидает повтора",RETRY_EXHAUSTED:"Лимит исчерпан",HUMAN_REQUIRED:"Нужно решение человека",RESPONSE_REJECTED:"Ответ отклонён"};
    const legacyContract=w.kind==="AGENT"&&w.failureCode==="bpmn-collective-contract";

    const deltaStop=w.state==="UNKNOWN"&&w.kind==="AGENT"&&w.failureCode==="bpmn-agent-patch-node-delta"&&!recovery?.checkpoint;
    const retryButton=!status?.canRestore&&edit&&active.automaticDispatch&&retryAllowed&&<button className="primary" disabled={busy} onClick={()=>{
    const attempt="Сначала проверим подключение. Запуск №"+((w.attempts??0)+1)+" потребует токены модели.";
    const reason=rejected?(window.confirm("Повторить задание по той же редакции? "+attempt)?"Повтор после ошибки проверки ответа":""):
     window.prompt("Подтвердите завершение прошлого вызова и укажите причину повтора. "+attempt);
    if(reason?.trim())void action(()=>R.retryAgent(connection,active.instance.id,w.taskId,w.inputSha256,reason.trim()));
   }}>{legacyContract||rejected?"Повторить с подсказкой":"Повторить только вызов цифрового двойника"}</button>;
    const past=historical.includes(w);
    const source=active.artifacts?.find(a=>a.revision.sourceTaskId===w.taskId)?.revision.id;
    const pinned=active.artifacts?.find(a=>a.revision.type===step?.artifactType&&a.revision.version===revision)?.revision.id;
    return <GraphRevision.Provider key={w.taskId} value={source??pinned??(past?"unresolved":undefined)}><article hidden={section!==(past?"history":"work")} className="panel runtime-work task-card" key={w.taskId} id={"work-"+w.taskId}>
     {past?<><button className="back-history" onClick={()=>go("history")}>↑ К истории</button>
      <h2>{workLabel(step,w)}</h2><small>{actorLabel(step,w)}</small></>:
      <WorkHeading detail={active} w={w} step={step} actor={identity?.id} editable={edit} revision={revision}/>}
     {w.state==="PENDING"&&w.failureCode?.match(/^model-gateway-http-502-codex-adapter-http-502-codex-exit-network-[1-9][0-9]*$/)&&
       <p className="notice">Codex завершился из-за сетевого сбоя. Повтор в очереди. Сохранённые порции остаются в черновике. Допускаются два автоматических повтора на задание.</p>}
     {deltaStop&&<div className="notice" role="status">
       <strong>Правка не прошла проверку. Предыдущая редакция сохранена.</strong>
       <p>Агенту нужно сверить изменяемые поля и связи с исходной редакцией. Менять настройки запуска не требуется.</p>
       {counts&&<p>Осталось попыток по содержанию · {Math.max(0,counts.contentLimit-counts.content)} из {counts.contentLimit}</p>}
       {!status?.canRebuild&&!exhausted&&retryButton}
     </div>}
     {!past&&step?.artifactType&&<StageDecisions work={active.work} destination={step.artifactType}/> }
     {budgetPause(w)&&<div className="notice" role="status">
      <strong>{w.failureCode==="missing-token-usage"?"Нет полных показаний шлюза":w.failureCode==="operation-token-limit"?"Достигнут лимит токенов задания":w.failureCode==="stage-token-limit"?"Достигнут лимит токенов этапа":"Достигнут лимит токенов запуска"}</strong>
      <p>Пауза по бюджету не расходует попытку. Откройте паспорт, чтобы увидеть расход по заданию, этапу и запуску.</p>
      <button onClick={()=>{go("passport");requestAnimationFrame(()=>document.getElementById("run-memory")?.scrollIntoView({block:"start"}));}}>Открыть настройки в паспорте</button></div>}
     {w.state==="UNKNOWN"&&w.failureCode?.startsWith("bpmn-assembly-")&&<div className="notice error">
      {!status?.total&&"Структура ещё не сохранена. "}{slotIssue&&<>Ошибка сборки · {slotIssue}</>}
     </div>}
     <ReworkControl key={w.taskId} work={w} live={status?.progress?.rework} filled={status?.filled}/>
     {status?.progress&&<div className="notice" role="status">
      <strong>Codex · прошло {status.progress.elapsed} с · до предела {Math.max(0,status.progress.hard-status.progress.elapsed)} с</strong>
      <progress aria-label="Время текущего вызова" max={status.progress.hard} value={status.progress.elapsed}/>
      <p>Остановка после {status.progress.idle} с без активности. Шкала показывает время вызова, доля готовности документа пока неизвестна.</p>
     </div>}
     {!!status?.total&&<div className="notice" role="status"><strong>{active.passport?.policy.strategy==="OBJECT"?"Объектная сборка · сохранено порций "+status.filled:"Сборка документа · сохранено "+status.filled+" из "+status.total}</strong>
      {!!status.pages&&active.passport?.policy.strategy==="OBJECT"&&<p>Записей MCP в последней порции · {status.pages}. Объём черновика · {status.savedChars} символов.</p>}
      {!!status.pages&&active.passport?.policy.strategy!=="OBJECT"&&<p>Текущий файл · сохранено фрагментов {status.pages}, символов {status.savedChars}. Продолжение с фрагмента {status.pages+1}.</p>}
      <p>При тех же исходных данных работа продолжится с недостающих частей. На проверку поступит только целый документ.</p></div>}
     {!deltaStop&&status&&labels[status.status]&&<p>{labels[status.status]}</p>}
  {w.state==="PENDING"&&(review||decide)&&<>
   <ValidationFailures receipt={report} raw={originalRaw}/>
   {latest&&<p role="status" className="notice">Повторная проверка сохранённой редакции · {latest.status} · попытка {retries.length} из 3. Решение человека не зарегистрировано.</p>}
   {review&&report?.status==="ERROR"&&report.receiptId&&(inlineReview||edit)&&retries.length<3&&
     <button type="button" disabled={busy||consultBusy} onClick={()=>action(()=>R.retryValidation(connection,active.instance.id,w.taskId,w.inputSha256,report.receiptId!))}>Повторить проверку сохранённой редакции</button>}
  </>}
  {teamReview&&w.state==="PENDING"&&(review||decide)&&<details><summary>Посмотреть обсуждение агентов</summary><TeamOpinions work={active.work} raw={originalRaw} role={step?.role??""}/></details>}
  {["agent.review","collective.review"].includes(w.operation)&&w.state==="COMPLETE"&&<details><summary>Заключение цифрового специалиста</summary><StoredOpinion work={w}/></details>}
  {!!policy&&!inlineReview&&w.state==="PENDING"&&(review||decide)&&<CollectiveResults replies={active.passport?.replies} work={active.work} raw={originalRaw} type={step!.artifactType} policy={policy} disabled/>}
  {w.state==="COMPLETE"&&reviewed?.externalApproval&&<p>
    Внешнее решение {reviewed.externalApproval.reference} · {new Date(reviewed.externalApproval.issued*1000).toLocaleString()}
    {reviewed.ciAttestation?.proof?.head&&<> · Git <code>{reviewed.ciAttestation.proof.head.slice(0,12)}</code></>}
  </p>}
  {inlineReview&&<GitHandoff key={active.instance.id+w.taskId+w.inputSha256}
    external={step?.externalApproval} pending={pending} onReady={packet=>setSigned(packet?{key:gateKey,packet}:undefined)}
    team={connection.team.id} run={active.instance.id} work={w} busy={busy||consultBusy}
    start={()=>void action(()=>R.startHandoff(connection,active.instance.id,w))}
    accept={(packet,feedback)=>void action(()=>R.returnHandoff(connection,active.instance.id,w,packet,feedback))}/>}
  {inlineReview&&<ReviewWorkspace signedOnly={signedOnly} repairAvailable={!signedOnly&&review&&report?.status==="FAIL"&&active.technicalRepairs?.includes(w.taskId)} failed={!!report&&report.status!=="PASS"} targets={decide&&planRow?.inputs.artifact===originalRaw?reviewTargets(planMeta?.approvalPlan,step?.role??""):undefined} pending={pending} summary={dirty=>policy&&<CollectiveResults replies={active.passport?.replies} work={active.work} raw={originalRaw} type={step!.artifactType} policy={policy} revision={revision}
    disabled={busy||consultBusy||dirty} onDiscuss={consultation?.work.taskId===w.taskId?text=>setTopic({task:w.taskId,text}):undefined}
    destinations={active.route?.handoffTargets?.[step!.artifactType]} onHandoff={review&&receipt?.status==="PASS"&&(!signedOnly||signedPacket)?feedback=>action(()=>signedOnly&&signedPacket?R.returnHandoff(connection,active.instance.id,w,signedPacket,feedback):R.complete(connection,active.instance.id,w.taskId,w.inputSha256,originalRaw,"APPROVE",feedback),true):undefined}
    onReturn={feedback=>action(()=>R.complete(connection,active.instance.id,w.taskId,w.inputSha256,review?originalRaw:"","REWORK",feedback),true)}/>}
    dialog={<>{consultation&&consultation.work.taskId===w.taskId&&<TwinConsultation topic={topic} key={"consultation:"+active.instance.id+":"+consultation.work.taskId+":"+consultation.work.inputSha256} connection={connection} runId={active.instance.id} work={consultation.work} role={consultation.role} teamRoles={consultation.teamRoles} busy={busy} onBusy={setConsultBusy} onApplied={row=>{setActive(row);setRuns(old=>[row.instance,...old.filter(x=>x.id!==row.instance.id)]);setNotes({});setEditing({});setConsultBusy(false);}}/>}</>} key={"review:"+gateKey+"|"+signedOnly} raw={originalRaw} previousApproved={previousApproved} owner={review} canEdit={!signedOnly&&canEditReview} busy={busy||consultBusy}
     onSubmit={(artifact,decision,feedback)=>void action(()=>R.complete(connection,active.instance.id,w.taskId,w.inputSha256,artifact,decision,feedback))}/>}
  {planMeta?.approvalPlan!==undefined&&(w.operation==="approval.plan"||(w.state==="PENDING"&&(review||decide)))&&<details><summary>Кто согласует документ</summary><ApprovalPlanView plan={planMeta.approvalPlan}/></details>}
  {w.kind==="HUMAN"&&typeof w.inputs.inputs==="string"&&<div className="runtime-story"><strong>Полученная история</strong><pre>{w.inputs.inputs}</pre></div>}
  {typeof w.result.story==="string"&&<div className="runtime-story"><strong>Фактический результат чтения</strong><pre>{w.result.story}</pre></div>}
  {typeof w.inputs.feedback==="string"&&w.inputs.feedback.trim()&&(w.operation==="agent.rework"||w.operation==="human.rework")&&<FeedbackView feedback={w.inputs.feedback}/>}
  {typeof w.result.feedback==="string"&&w.result.feedback.trim()&&w.state==="COMPLETE"&&<details><summary>Замечания согласующего</summary><FeedbackView feedback={w.result.feedback}/></details>}
  {oldRaw&&currentRaw&&(["agent.rework","agent.integrate","collective.integrate"].includes(w.operation)||((review||decide)&&w.state==="PENDING"))&&<details><summary>Посмотреть изменения в документе</summary><ArtifactDiff before={oldRaw} after={currentRaw}/></details>}
  {typeof w.result.artifact==="string"&&<details className="artifact-result"><summary>Открыть результат как документ</summary><ArtifactDocument raw={w.result.artifact} heading="Результат задания" status={artifactStates[active.artifacts?.find(a=>a.revision.sourceTaskId===w.taskId)?.status??""]??"Редакция процесса"}/></details>}
  {!inlineReview&&w.kind==="HUMAN"&&w.state==="PENDING"&&typeof w.inputs.artifact==="string"&&!(editing[w.taskId]&&identity?.id===w.assignee&&review)&&<ArtifactDocument raw={form.artifact} heading={review?"Проект для ручного ревью":"Редакция на рассмотрении"} status={review?"Не утверждён":"Решение ещё не принято"}/>}
  {step?.artifactType==="requirements"&&w.state==="PENDING"&&typeof w.inputs.artifact==="string"&&w.kind==="HUMAN"&&<OpenSpecPreview key={active.instance.id+"|"+w.taskId+"|"+w.inputSha256} connection={connection} runId={active.instance.id} taskId={w.taskId}/>}
  {w.state==="PENDING"&&(w.kind==="SERVICE"||w.kind==="AGENT")&&edit&&!active.automaticDispatch&&!budgetPause(w)&&<button className="primary" disabled={busy} onClick={()=>void action(()=>R.dispatch(connection,active.instance.id,w.taskId,w.inputSha256))}>{w.operation==="git.pr.await"?"Проверить решение GitHub":w.kind==="AGENT"?"Выдать задание цифровому двойнику":"Выполнить операцию"}</button>}
  {!inlineReview&&w.state==="PENDING"&&w.kind==="HUMAN"&&identity?.id===w.assignee&&<>
    {!decide&&(diagnostic?<label>Комментарий к проверке<textarea value={form.artifact} maxLength={6000} onChange={e=>update("artifact",e.target.value)} rows={4}/></label>:review?<><div className="actions"><button disabled={busy} onClick={()=>setEditing(old=>({...old,[w.taskId]:!old[w.taskId]}))}>{editing[w.taskId]?"Предпросмотр документа":"Редактировать документ по пунктам"}</button>{editing[w.taskId]&&<button disabled={busy} onClick={()=>{if(window.confirm("Отменить несохранённые изменения?")){update("artifact",String(w.inputs.artifact??""));setEditing(old=>({...old,[w.taskId]:false}));}}}>Отменить правки</button>}</div>{editing[w.taskId]&&<ArtifactDocumentEditor raw={form.artifact} expectedType={step?.artifactType??""} disabled={busy} onChange={value=>update("artifact",value)}/>}</>:<ArtifactDocumentEditor raw={form.artifact} expectedType={step?.artifactType??""} disabled={busy} onChange={value=>update("artifact",value)}/>)}
    {(review||decide)&&<><label>Решение<select value={form.decision} onChange={e=>update("decision",e.target.value)}><option value="">Выберите решение</option><option value="APPROVE">Согласовать</option><option value="REWORK">На доработку</option><option value="REJECT">Отклонить</option></select></label>{form.decision==="REWORK"||form.decision==="REJECT"?<FeedbackEditor raw={form.artifact} feedback={form.feedback} onChange={value=>update("feedback",value)} disabled={busy}/>:<p className="muted tiny">При согласовании комментарий не обязателен. Для возврата выберите пункт и опишите замечание.</p>}</>}
    <button className="primary" disabled={busy||(!decide&&(!form.artifact.trim()||(!diagnostic&&(!parseArtifact(form.artifact)||!!artifactIssue(parseArtifact(form.artifact)!)))))||((review||decide)&&(!form.decision||(form.decision!=="APPROVE"&&!validFeedback(form.feedback,parseArtifact(form.artifact)))))} onClick={()=>void action(()=>R.complete(connection,active.instance.id,w.taskId,w.inputSha256,decide?"":form.artifact,form.decision,form.decision==="APPROVE"?"":form.feedback))}>{review||decide?"Зафиксировать решение":"Завершить задание"}</button>
  </>}
  {oldPeer&&<div className="notice"><strong>В старом маршруте осталось согласование независимого разработчика</strong>
    <p>Платформа отменит это задание и заново определит согласующих для текущей редакции. Решения по другим ролям останутся в истории.</p>
    <button disabled={busy} onClick={()=>void action(()=>R.replan(connection,active.instance.id,w.taskId,w.inputSha256))}>Пересчитать согласования без независимого разработчика</button></div>}
  {!oldPeer&&w.state==="PENDING"&&w.kind==="HUMAN"&&identity?.id!==w.assignee&&<p className="muted">Войдите под назначенным исполнителем. Оператор не может подменить его решение.</p>}
  {edit&&w.kind!=="HUMAN"&&<AttemptHistory key={w.taskId+w.state+w.attempts} connection={connection} id={active.instance.id} w={w} info={recovery} canCheck={!!identity?.permissions.includes("projects:manage")}/>}
  {w.state==="CLAIMED"&&edit&&recovery?.leaseUntil&&<p>Срок выполнения до {new Date(recovery.leaseUntil).toLocaleString("ru-RU")}</p>}
  {w.state==="CLAIMED"&&edit&&(!recovery?.leaseUntil||Date.parse(recovery.leaseUntil)<=Date.now())&&<details><summary>Задание выполняется слишком долго?</summary><button disabled={busy} onClick={()=>void action(()=>R.recover(connection,active.instance.id,w.taskId))}>Проверить истёкший срок исполнения (30 минут)</button></details>}
  {!deltaStop&&w.failureCode&&!budgetPause(w)&&!(w.state==="UNKNOWN"&&w.operation==="artifact.validate")&&<p className={rejected&&w.state==="PENDING"?"notice":"notice error"}>{w.failureCode==="bpmn-retry-context-capacity"?"Недостаточно места для исходных полей, связей и замечаний. Запрос остановлен до обращения к модели. Проверьте лимиты входного контекста и чтений общей памяти.":status?.formatHint||failureMessage(w.failureCode)} {rejected&&w.state==="PENDING"&&active.automaticDispatch&&"Двойник автоматически подготовит исправленный ответ."} Попыток — {w.attempts??0}.</p>}
  {counts&&w.state==="UNKNOWN"&&(!deltaStop||counts.preflight)&&<p>{retrySummary(counts)}{counts.preflight&&<><br/>Автоповтор не запущен. {preflightGuidance(counts.preflight)||"Проверьте подключение."}</>}</p>}
  {w.state==="UNKNOWN"&&<>{w.kind==="AGENT"&&!recovery?.checkpoint?<>
   {status?.canRestore?<div className="notice">
    <strong>Можно восстановить текущее задание</strong>
    <p>Одна попытка исправления с проверкой черновика. При подтверждённом сетевом сбое возможны автоматические повторы. Принятые этапы и задачи Kaneo не повторятся. Действуют лимиты токенов.</p>
    {edit&&active.automaticDispatch?<button className="primary" type="button" disabled={busy} onClick={()=>{
      if(window.confirm("Восстановить задание и запустить попытку №"+((w.attempts??0)+1)+"? Агент израсходует токены. При новом отказе потребуется ваше решение."))
        void action(()=>R.restoreAgent(connection,active.instance.id,w));
    }}>Восстановить задание</button>:<p>{edit?"Автоматическое выполнение отключено.":"Восстановление доступно оператору."}</p>}
   </div>:status?.canRebuild?<div className="notice">
    Лимит исправлений исчерпан. Можно один раз открыть дополнительную серию попыток только для этого задания. Редакция, история и задачи Kaneo сохранятся.
    {edit&&active.automaticDispatch?<button type="button" disabled={busy} onClick={()=>{
     if(window.confirm("Продолжить текущее задание после проверки модели? Будут использованы токены модели. Завершённые этапы не повторятся."))
      void action(()=>R.rebuildAgent(connection,active.instance.id,w.taskId,w.inputSha256));
    }}>Продолжить текущее задание</button>:<p>{edit?"Проверьте доступность автоматического выполнения.":"Продолжение доступно оператору."}</p>}
   </div>:exhausted?<p className="notice">Повтор недоступен. Принятые документы сохранены.</p>:deltaStop&&edit&&active.automaticDispatch&&retryAllowed?null:<p className="notice error">
    {legacyContract?"Проверьте завершение прошлого вызова. Можно продолжить эту историю.":rejected?"Ответ отклонён. Новая редакция не сохранена.":"Перед повтором проверьте, что предыдущий вызов завершился."}
    {" "}Задачи Kaneo и остальные шаги не повторяются. Всего запусков — {w.attempts??0}.
    {!retryAllowed?" Повтор недоступен.":!edit?" Повтор доступен оператору.":""}
   </p>}
   {!deltaStop&&retryButton}
  </>:<ServiceRecovery w={w} info={recovery} editable={edit&&active.instance.state==="ACTIVE"&&active.publication.profile.startsWith("PRODUCT_")} busy={busy} run={mode=>void action(async()=>{
     try{return mode==="READ"?await R.reconcile(connection,active.instance.id,w.taskId,w.inputSha256,["kaneo.task.publish","kaneo.task.completePr"].includes(w.operation)):
         await R.recoverService(connection,active.instance.id,w,mode);}
     catch(error){setActive(await R.detail(connection,active.instance.id));throw error;}
   })}/>}</>}
  </article></GraphRevision.Provider>;})}
 <footer hidden={section!=="work"} className="run-footer">
  {latest&&<button onClick={()=>focusWork(latest.taskId)}>✓ Последний шаг · {workLabel(active.route?.steps.find(s=>s.id===latest.activityId),latest)} →</button>}
  {storyBody&&<details><summary>Исходная задача</summary><p>{storyBody}</p></details>}
 </footer>
 </GraphProvider>
 </div>}
 </section>;
}
