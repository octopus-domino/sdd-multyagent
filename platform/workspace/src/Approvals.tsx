import {useState,type FormEvent} from "react";
import {api,errorText} from "./api";
import {allowedActions,currentQA,stageNames} from "./view-model";
import type {Action,Details,Identity,Receipt} from "./types";
import {ValidationReport} from "./ValidationReport";
import {usePoll} from "./usePoll";
import {approvalsReady} from "./approval-model";
import type {RunApprovalView} from "./approval-types";

const actionNames:Record<Action,string>={APPROVE:"Утвердить этап",REWORK:"Вернуть на доработку",QA_PASS:"Подтвердить проверки QA",QA_FAIL:"Зафиксировать отрицательную оценку QA"};
/** Показывает только реальные данные квитанции, не вычисляет успешность из текста агента. */
export function ReceiptCard({receipt}:{receipt:Receipt}){
  return <article className="receipt"><div className="panel-heading"><h3>Квитанция Sandbox</h3><span className={"status "+(receipt.status==="PASS"?"complete":receipt.status==="FAIL"||receipt.status==="ERROR"?"blocked":"ready")}>{receipt.status}</span></div>
    <dl><dt>ID</dt><dd className="mono wrap">{receipt.receiptId}</dd><dt>Профиль</dt><dd>{receipt.profile}</dd><dt>Код выхода</dt><dd>{receipt.result?.exitCode??"Не подтверждён"}</dd><dt>Причина</dt><dd>{receipt.result?.reason??"—"}</dd><dt>Время</dt><dd>{receipt.result?.durationMs!==undefined?receipt.result.durationMs+" мс":"—"}</dd><dt>Хеш файлов</dt><dd className="mono wrap">{receipt.bundleSha256}</dd><dt>Образ</dt><dd className="mono wrap">{receipt.result?.imageId??"—"}</dd><dt>Хеш вывода</dt><dd className="mono wrap">{receipt.result?.outputSha256??"—"}</dd></dl>
    <p className="tiny muted">Нулевой код выхода не доказывает полноту тестов. QA проверяет соответствие исходников, набор проверок и их независимость.</p>
  </article>;
}
export function Evidence({token,details}:{token:string;details:Details}){
  const [id,setId]=useState(""),[snapshot,setSnapshot]=useState(details.summary.snapshotSha256),[receipt,setReceipt]=useState<Receipt|null>(null),[error,setError]=useState(""),[busy,setBusy]=useState(false);
  async function inspect(e:FormEvent){e.preventDefault();setBusy(true);setReceipt(null);setError("");try{
    setReceipt(await api<Receipt>(token,"/v1/workspace/runs/"+details.summary.id+"/evidence",
      {receiptId:id.trim(),snapshotSha256:snapshot,expectedVersion:details.summary.version}));
  }catch(e){setError(errorText(e));}finally{setBusy(false);}}
  const known=details.decisions.filter(d=>d.stage==="IMPLEMENT"&&["QA_PASS","APPROVE"].includes(d.decision)&&d.evidenceRef);
  return <section className="panel"><div className="panel-heading"><div><h2>Проверки и квитанции</h2><p className="muted">Квитанции из Tool Gateway. Запуск Sandbox выполняется отдельно уполномоченным клиентом.</p></div></div>
    {details.history.filter(d=>d.validation).map(d=><details className="source-item" key={d.stepId+d.attempt}><summary>{d.stepId} · попытка {d.attempt} · {d.validation?.status}</summary><ValidationReport report={d.validation}/></details>)}
    {known.length>0&&<div className="receipt-links">{known.map((d,i)=><button key={i} onClick={()=>{setId(d.evidenceRef!);setSnapshot(d.snapshotSha256);setReceipt(null);}}>{d.decision} · {d.actor} · {d.evidenceRef?.slice(0,8)}</button>)}</div>}
    <form className="form-grid" onSubmit={inspect}><label>UUID квитанции<input required value={id} maxLength={36} onChange={e=>{setId(e.target.value);setReceipt(null);}} placeholder="xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"/></label><label>Снимок материалов<input required value={snapshot} onChange={e=>{setSnapshot(e.target.value);setReceipt(null);}} maxLength={64}/></label><button className="primary" disabled={busy}>{busy?"Получение…":"Проверить квитанцию"}</button></form>
    {error&&<p role="alert" className="notice error">{error}</p>}{receipt&&<ReceiptCard receipt={receipt}/>}
    {!receipt&&<p className="muted">Результат не загружен. Успех не предполагается.</p>}
  </section>;
}
/** Только отдельный человек с нужным разрешением может принять решение о конкретном снимке. */
export function Approval({token,me,details,onChanged}:{token:string;me:Identity;details:Details;onChanged:()=>void}){
  const s=details.summary;
  const allValidated=details.drafts.length>0&&details.drafts.every(d=>d.validation?.status==="PASS"&&!!d.validation.receiptId);
  const specialized=usePoll<RunApprovalView>(token,"/v1/approvals/runs/"+s.id,s.version);
  const allApproved=approvalsReady(specialized.data,s.version);
  const actions=allowedActions(me,s,details.creator).filter(a=>allValidated&&allApproved||a==="REWORK"||a==="QA_FAIL");
  const qa=currentQA(s);
  const [action,setAction]=useState<Action>(actions[0]??"REWORK");
  const [evidence,setEvidence]=useState(""),[external,setExternal]=useState(""),[feedback,setFeedback]=useState("");
  const [arch,setArch]=useState(true),[receiptId,setReceiptId]=useState(qa?.receiptId??qa?.evidenceRef??"");
  const [receipt,setReceipt]=useState<Receipt|null>(null),[error,setError]=useState(""),[busy,setBusy]=useState(false);
  const requiresReceipt=s.stage==="IMPLEMENT"&&(action==="QA_PASS"||action==="APPROVE");
  const validReceipt=receipt?.receiptId===receiptId.trim()&&receipt.status==="PASS"&&receipt.result?.exitCode===0&&receipt.snapshotSha256===s.snapshotSha256;
  async function inspect(){
    setBusy(true);setError("");setReceipt(null);
    try {setReceipt(await api<Receipt>(token,"/v1/workspace/runs/"+s.id+"/evidence",{expectedVersion:s.version,snapshotSha256:s.snapshotSha256,receiptId:receiptId.trim()}));}
    catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  async function submit(e:FormEvent){
    e.preventDefault();
    if(!actions.includes(action)||requiresReceipt&&!validReceipt)return;
    if(!window.confirm(actionNames[action]+" для редакции "+s.version+"?"))return;
    setBusy(true);setError("");
    try{
      await api(token,"/v1/runs/"+s.id+"/decision",{
        expectedVersion:s.version,snapshotSha256:s.snapshotSha256,decision:action,
        evidenceRef:requiresReceipt?receiptId.trim():evidence.trim(),
        ...(external.trim()&&s.stage==="DESIGN"&&action==="APPROVE"?{externalRef:external.trim()}:{}),
        ...(feedback.trim()?{feedback:feedback.trim()}:{}),
        ...(s.stage==="DESIGN"&&action==="APPROVE"?{architectureReviewRequired:arch}:{})});
      onChanged();
    }catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  if((s.graphVersion??0)>=3&&s.approvalPhase!=="GATE")return <section className="panel"><h2>Утверждение этапа пока недоступно</h2><p>Сначала завершите ревью постановки и индивидуальное согласование инженерных артефактов. Переход к зависимым заданиям выполняется автоматически.</p></section>;
  return <section className="panel approval-panel"><span className="eyebrow">Контрольная точка · {s.stage==="DESIGN"?"G-DESIGN":s.stage==="IMPLEMENT"?"G-IMPLEMENT":"G-RELEASE"}</span>
    <h2>{stageNames[s.stage]}</h2><p className="muted">Редакция процесса {s.version} · снимок <span className="mono wrap">{s.snapshotSha256}</span></p>
    {s.stage==="IMPLEMENT"&&<div className="notice"><strong>Владелец технической готовности — ИТ-лид.</strong><p>QA подтверждает проверки отдельно. ИТ-лид не может утвердить этап без независимого QA_PASS по той же квитанции. Архитектор участвует по применимости.</p><p>Оценка QA: <strong>{qa?qa.decision+" · "+qa.actor:"Не зафиксирована"}</strong></p></div>}
    {!allApproved&&<p className="notice error">Не завершены специализированные согласования. Проверьте раздел «Согласования артефактов».</p>}
    {!allValidated&&<p className="notice error">Не подтверждены обязательные проверки формата текущих артефактов. Положительные решения недоступны.</p>}
    {!actions.length?<p className="muted">Для текущего состояния и вашей учётной записи нет доступных решений.</p>:<form className="form-grid" onSubmit={submit}>
      <label>Решение<select value={action} onChange={e=>{setAction(e.target.value as Action);setError("");}}>{actions.map(a=><option key={a} value={a}>{actionNames[a]}</option>)}</select></label>
      {requiresReceipt?<><label>UUID успешной квитанции<input required maxLength={36} value={receiptId} readOnly={action==="APPROVE"} onChange={e=>{setReceiptId(e.target.value);setReceipt(null);}}/></label><button type="button" disabled={busy||!receiptId.trim()} onClick={()=>void inspect()}>Получить фактический результат</button>{receipt&&<ReceiptCard receipt={receipt}/>}</>:
        <label>Ссылка на доказательства или решение<input required maxLength={300} value={evidence} onChange={e=>setEvidence(e.target.value)}/></label>}
      {s.stage==="DESIGN"&&action==="APPROVE"&&<><label className="check"><input type="checkbox" checked={arch} disabled={details.externalApprovalRequired} onChange={e=>setArch(e.target.checked)}/> Требуется архитектурное ревью реализации</label>
        {details.externalApprovalRequired&&<label>Ссылка на внешнее согласование<input required maxLength={300} value={external} onChange={e=>setExternal(e.target.value)}/></label>}</>}
      <label>{action==="REWORK"?"Обязательные замечания для доработки":"Комментарий / обоснование"}<textarea required={action==="REWORK"||s.stage==="DESIGN"&&action==="APPROVE"&&!arch} rows={4} maxLength={1500} value={feedback} onChange={e=>setFeedback(e.target.value)}/></label>
      {error&&<p role="alert" className="notice error">{error}</p>}
      <button className={action==="APPROVE"||action==="QA_PASS"?"primary":"secondary"} disabled={busy||!actions.includes(action)||(requiresReceipt?!validReceipt:!evidence.trim())}>{busy?"Отправка…":actionNames[action]}</button>
    </form>}
    <p className="tiny muted">Утверждение относится к этому снимку. Реальное слияние в Сфере Код и промышленная поставка не выполняются этим интерфейсом.</p>
  </section>;
}
