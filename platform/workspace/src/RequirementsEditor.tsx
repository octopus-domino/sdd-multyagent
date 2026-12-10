import {useState,type FormEvent} from "react";
import {api,errorText} from "./api";
import type {ArtifactValidation,Details,Draft,Identity} from "./types";
import {ValidationReport} from "./ValidationReport";

type Node={id:string;kind:"REQUIREMENT"|"CRITERION";title:string;statement:string;links:string[]};
type Document={title:string;summary:string;nodes:Node[]};
export function canEditRequirements(me:Identity,details:Details,draft:Draft){
  const s=details.summary;
  return details.workflowCurrent!==false&&s.graphVersion===3&&s.stage==="DESIGN"&&
    (s.status==="WAITING_HUMAN"||s.status==="BLOCKED")&&me.id!==details.creator&&
    me.permissions.includes("approve:analyst")&&draft.stepId==="requirements"&&
    details.drafts.some(d=>d.stepId==="requirements"&&d.attempt===draft.attempt&&d.sha256===draft.sha256);
}
export function RequirementsEditor({token,details,draft,onChanged}:{token:string;details:Details;draft:Draft;onChanged:()=>void}){
  const [form,setForm]=useState<Document|null>(null),[reason,setReason]=useState(""),[busy,setBusy]=useState(false),[error,setError]=useState(""),[report,setReport]=useState<ArtifactValidation|null>(null);
  function open(){
    try{
      const data=JSON.parse(draft.content);
      if(!Array.isArray(data.nodes))throw Error();
      setForm({title:data.title,summary:data.summary,nodes:data.nodes.map((n:Node)=>({id:n.id,kind:n.kind,title:n.title,statement:n.statement,links:[...n.links]}))});
      setError("");setReport(null);
    }catch{setError("Не удалось открыть структурированное ТЗ.");}
  }
  function change(index:number,patch:Partial<Node>){
    setForm(old=>old?{...old,nodes:old.nodes.map((n,i)=>i===index?{...n,...patch}:n)}:old);
    setReport(null);
  }
  function nextId(prefix:string,nodes:Node[]){
    let n=1;while(nodes.some(x=>x.id===prefix+"_"+String(n).padStart(3,"0")))n++;
    return prefix+"_"+String(n).padStart(3,"0");
  }
  function addRequirement(){
    setForm(old=>{
      if(!old||old.nodes.length>28)return old;
      const id=nextId("REQ",old.nodes),criterion=nextId("AC",old.nodes);
      return {...old,nodes:[...old.nodes,{id,kind:"REQUIREMENT",title:"",statement:"",links:[]},{id:criterion,kind:"CRITERION",title:"",statement:"",links:[id]}]};
    });setReport(null);
  }
  function addCriterion(id:string){
    setForm(old=>old&&old.nodes.length<30?{...old,nodes:[...old.nodes,{id:nextId("AC",old.nodes),kind:"CRITERION",title:"",statement:"",links:[id]}]}:old);
    setReport(null);
  }
  async function save(e:FormEvent){
    e.preventDefault();if(!form||!reason.trim()||busy)return;
    if(!window.confirm("Сохранить новую редакцию ТЗ и отправить её на повторное согласование? Зависимые материалы утратят актуальность."))return;
    setBusy(true);setError("");setReport(null);
    try{
      const result=await api<{saved:boolean;validation:ArtifactValidation}>(token,"/v1/workspace/runs/"+details.summary.id+"/requirements/edit",{
        expectedVersion:details.summary.version,snapshotSha256:details.summary.snapshotSha256,
        attempt:draft.attempt,sha256:draft.sha256,...form,reason:reason.trim()});
      setReport(result.validation);
      if(result.saved){setForm(null);setReason("");onChanged();}
      else setError("Изменения не сохранены. Исправьте ошибки формальной проверки и повторите сохранение.");
    }catch(e){setError(errorText(e));}finally{setBusy(false);}
  }
  return <section className="note-form"><div className="panel-heading"><h3>Редактирование ТЗ человеком-аналитиком</h3>{!form&&<button className="primary" onClick={open}>Редактировать пункты ТЗ</button>}</div>
    {!form?<p className="muted">Изменяйте формулировки, добавляйте требования и критерии. Сохранение не является утверждением.</p>:
    <form className="form-grid" onSubmit={save}>
      <p className="notice">Редактируется копия редакции {draft.attempt}. Старые ID сохраняются; каждое новое требование должно иметь критерий приёмки. Новая версия пройдёт проверки и согласование. Лимит: 30 объектов, 6000 символов в JSON.</p>
      <label>Название<input required maxLength={200} disabled={busy} value={form.title} onChange={e=>setForm({...form,title:e.target.value})}/></label>
      <label>Описание и открытые вопросы<textarea required rows={3} maxLength={3000} disabled={busy} value={form.summary} onChange={e=>setForm({...form,summary:e.target.value})}/></label>
      {form.nodes.map((node,i)=><fieldset className="panel" key={node.id} disabled={busy}>
        <legend>{node.kind==="REQUIREMENT"?"Требование":"Критерий приёмки"} · {node.id}</legend>
        <label>Название<input required maxLength={200} value={node.title} onChange={e=>change(i,{title:e.target.value})}/></label>
        <label>{node.kind==="REQUIREMENT"?"Формулировка":"Условия и ожидаемый результат"}<textarea required rows={4} maxLength={1500} value={node.statement} onChange={e=>change(i,{statement:e.target.value})}/></label>
        {node.kind==="CRITERION"&&<><p>Связанные требования:</p>{form.nodes.filter(n=>n.kind==="REQUIREMENT").map(req=><label className="check" key={req.id}><input type="checkbox" checked={node.links.includes(req.id)} onChange={e=>change(i,{links:e.target.checked?[...node.links,req.id]:node.links.filter(x=>x!==req.id)})}/>{req.id} — {req.title||"Новое требование"}</label>)}</>}
        {node.kind==="REQUIREMENT"&&<button type="button" disabled={form.nodes.length>=30} onClick={()=>addCriterion(node.id)}>Добавить критерий</button>}
      </fieldset>)}
      <button type="button" disabled={busy||form.nodes.length>28} onClick={addRequirement}>+ Добавить требование и критерий</button>
      <label>Причина изменения<textarea required maxLength={1500} rows={3} disabled={busy} value={reason} onChange={e=>setReason(e.target.value)}/></label>
      <div className="actions"><button className="primary" disabled={busy||!reason.trim()}>{busy?"Выполняется проверка…":"Сохранить и отправить на согласование"}</button><button type="button" disabled={busy} onClick={()=>{setForm(null);setError("");setReport(null);}}>Отмена</button></div>
    </form>}
    {error&&<p role="alert" className="notice error">{error}</p>}
    {report&&!form&&<p role="status">Новая редакция сохранена. Ожидается согласование.</p>}
    {report&&form&&<ValidationReport report={report}/>}
  </section>;
}
