import {missingRefs,referenceRemark} from "./api-references";
import {artifactNames,roles} from "./RuntimeRoute";
import {FileSource} from "./FileSource";
import {ApiOverview} from "./ApiOverview";
import {ArchitectureModel} from "./ArchitectureModel";
import {bindModel,modelFile,modelIssue,readModel,repairDescriptions} from "./architecture-model";
import {useId,useLayoutEffect,useState,type ReactNode} from "react";
import {Names,Readable,ChangePreview,useGraphRemark} from "./GraphReader";
import {ArtifactDiff} from "./ArtifactReview";
import {planOwners,oversizedStatements,parseArtifact,requirementGroups,addCriterion,addTypedNode,editNodeFields,documentDiff,reviewEditIssue,
 remarkFeedback,validFeedback,type ArtifactDocument as Doc,type ArtifactNode,type Remark} from "./artifact-document";

const labels:Record<string,string>={REQUIREMENT:"Требование",CRITERION:"Критерий приёмки",ADR:"Архитектурное решение",ARCH_MODEL:"Архитектурная модель",INTERFACE:"Интерфейс",SCENARIO:"Тестовый сценарий",TASK:"Задача",IMPLEMENTATION:"Реализация",CONTRACT_TEST:"Контрактная проверка",AUTOTEST:"Автотест",REVIEW:"Ревью",DEPLOYMENT:"Поставка",RUNBOOK:"Инструкция"};
function NodeEditor({node,doc,disabled,change}:{node:ArtifactNode;doc:Doc;disabled:boolean;change:(patch:Partial<ArtifactNode>)=>void}){
 const [links,setLinks]=useState(node.links.join(", "));
 return <div className="review-inline-editor">
  <label>Название<input maxLength={200} disabled={disabled} value={node.title} onChange={e=>change({title:e.target.value})}/></label>
  <label>{node.kind==="CRITERION"?"Условия и ожидаемый результат":"Формулировка"}<textarea disabled={disabled} rows={4} value={node.statement} onChange={e=>change({statement:e.target.value})}/></label>
  {node.kind==="CRITERION"&&doc.stepId==="requirements"?<fieldset><legend>Связанные требования</legend>{doc.nodes.filter(n=>n.kind==="REQUIREMENT").map(r=><label className="check" key={r.id}><input disabled={disabled} type="checkbox" checked={node.links.includes(r.id)} onChange={e=>change({links:e.target.checked?[...node.links,r.id]:node.links.filter(id=>id!==r.id)})}/>{r.title||r.id}</label>)}</fieldset>:<label>Ссылки на инженерные объекты (ID через запятую)<textarea disabled={disabled} rows={2} value={links} onChange={e=>{setLinks(e.target.value);change({links:e.target.value.split(/[\s,;]+/).filter(Boolean)});}}/></label>}
  {node.kind==="INTERFACE"||typeof node.operationId==="string"?<label>operationId<input disabled={disabled} maxLength={128} value={node.operationId??""} onChange={e=>change({operationId:e.target.value})}/></label>:null}
  {["ARCH_MODEL","IMPLEMENTATION","AUTOTEST","DEPLOYMENT"].includes(node.kind)||typeof node.file==="string"?<label>Файл<select disabled={disabled} value={node.file??""} onChange={e=>change({file:e.target.value})}><option value="">Выберите файл</option>{Object.keys(doc.files).map(f=><option key={f}>{f}</option>)}</select></label>:null}
  {node.kind==="TASK"&&<>
   <label>Этап приёмки работы<select disabled={disabled} value={String(node.artifactType??"")} onChange={e=>change({artifactType:e.target.value,role:planOwners[e.target.value]??""})}>
    <option value="">Выберите этап</option>{Object.keys(planOwners).map(t=><option key={t} value={t}>{artifactNames[t]??t}</option>)}
   </select></label>
   <p>Исполнитель · {roles[String(node.role)]??"определяется по этапу"}</p>
  </>}
 </div>;
}

export function ReviewWorkspace({signedOnly,repairAvailable,failed,targets,summary,dialog,pending,raw,previousApproved,owner,canEdit,busy,onSubmit}:{signedOnly?:boolean;repairAvailable?:boolean;failed?:boolean;targets?:{pending:string[];retained:string[]};summary?:(dirty:boolean)=>ReactNode;dialog?:ReactNode;pending?:boolean;raw:string;previousApproved?:string;owner:boolean;canEdit:boolean;busy:boolean;onSubmit:(artifact:string,decision:string,feedback:string)=>void}){
 const editorId=useId();
 const [showAll,setShowAll]=useState(false);
 const [draft,setDraft]=useState(raw),[expanded,setExpanded]=useState<string[]>([]),[remarks,setRemarks]=useState<Record<string,string>>({}),[note,setNote]=useState("");
 const [focusRemark,setFocusRemark]=useState("");
 useGraphRemark(raw,id=>{
  setShowAll(true);
  setRemarks(old=>Object.hasOwn(old,id)?old:{...old,[id]:""});
  setFocusRemark(id);
 });
 useLayoutEffect(()=>{
  if(!focusRemark)return;
  const row=document.getElementById(editorId+"-"+focusRemark);
  row?.scrollIntoView({block:"center"});
  row?.querySelector<HTMLTextAreaElement>(".review-remark textarea")?.focus({preventScroll:true});
  setFocusRemark("");
 },[editorId,focusRemark]);
 const base=parseArtifact(raw),doc=parseArtifact(draft);
 if(!base||!doc)return <p className="notice error">Не удалось открыть документ для структурированного ревью.</p>;
 const over=oversizedStatements(doc);
 const groups=requirementGroups(doc),changes=documentDiff(base,doc),changed=changes.length>0;
 const prior=previousApproved?parseArtifact(previousApproved):null;
 const priorChanges=prior&&prior.stepId===doc.stepId?documentDiff(prior,base):[];
 const deltaOnly=(!!targets||priorChanges.length>0)&&!showAll;
 const changedIds=new Set([...(targets?.pending??priorChanges.map(c=>c.target)),...changes.map(c=>c.target)]);
 const visibleNode=(id:string)=>!deltaOnly||changedIds.has(id);
 const visibleGroup=(g:(typeof groups.groups)[number])=>visibleNode(g.requirement.id)||g.criteria.some(c=>visibleNode(c.id));
 const comments:Remark[]=Object.entries(remarks).map(([target,text])=>({target,text}));
 const feedback=remarkFeedback(comments);
 const hasRemarks=comments.length>0,readyRemarks=hasRemarks&&validFeedback(feedback,base)&&!remarks["FILE:"+modelFile]?.split("\n").some(line=>line.trimEnd().endsWith(" —"));
 const modelRaw=doc.stepId==="architecture-model"?doc.files[modelFile]:undefined;
 const bound=bindModel(doc);
 const repair=repairDescriptions(doc);
 const model=modelRaw&&readModel(modelRaw);
 const issue=changed?(reviewEditIssue(doc,draft)||(modelRaw!==undefined?(model?modelIssue(model):"Проверьте структуру архитектурной модели."):"")):"";
 const apiTarget="FILE:openapi.json";
 const missing=failed&&doc.stepId==="api"?missingRefs(doc.files["openapi.json"]):[];
 const fileTarget="FILE:"+modelFile;
 const commentModel=(address:string)=>{
  setShowAll(true);
  setRemarks(old=>({...old,[fileTarget]:[old[fileTarget],address+" — "].filter(Boolean).join("\n")}));
  requestAnimationFrame(()=>{
   const input=document.getElementById(editorId+"-comment") as HTMLTextAreaElement|null;
   input?.focus();
   input?.setSelectionRange(input.value.length,input.value.length);
  });
 };
 const change=(next:Doc)=>setDraft(JSON.stringify(next));
 const reveal=(id:string)=>requestAnimationFrame(()=>document.getElementById(editorId+"-"+id)?.scrollIntoView({block:"center",behavior:"smooth"}));
 const addNode=()=>{const next=addTypedNode(doc);const ids=next.nodes.filter(n=>!doc.nodes.some(p=>p.id===n.id)).map(n=>n.id);change(next);setExpanded(old=>[...old,...ids]);if(ids.length)reveal(ids[0]);};
 const addButton=(className?:string)=><button type="button" className={className} disabled={busy||doc.nodes.length>(doc.stepId==="requirements"?126:127)} onClick={addNode}>{doc.stepId==="requirements"?"＋ Добавить требование и критерий":"＋ Добавить инженерный пункт"}</button>;
 const toggle=(id:string)=>setExpanded(old=>old.includes(id)?old.filter(x=>x!==id):[...old,id]);
 const beginRemark=(target:string)=>setRemarks(old=>Object.hasOwn(old,target)?old:{...old,[target]:""});
 const removeRemark=(target:string)=>setRemarks(old=>Object.fromEntries(Object.entries(old).filter(([id])=>id!==target)));
 const discard=()=>{if(!changed||window.confirm("Отменить только несохранённые правки? Замечания останутся.")){setDraft(raw);setExpanded([]);setNote("");}};
 const submitEdits=()=>{
  if(!changed||issue||hasRemarks||busy)return;
  if(window.confirm("Сохранить точные правки и согласовать новую редакцию в своей области при успешной автоматической проверке? При ошибке проверки согласование не засчитывается.")){
   onSubmit(draft,"APPROVE",owner?"":note);
  }
 };
 const submitDecision=(decision:"APPROVE"|"REWORK"|"REJECT")=>{
  if(busy||changed||(decision==="APPROVE"?hasRemarks:!readyRemarks))return;
  if(decision==="REJECT"&&!window.confirm("Отклонить текущую редакцию? Процесс может быть остановлен согласно BPMN."))return;
  onSubmit(owner?raw:"",decision,decision==="APPROVE"?"":feedback);
 };
 const remarkForm=(target:string):ReactNode=>Object.hasOwn(remarks,target)&&<div className="review-remark">
  <label>Замечание к {target==="DOCUMENT"?"документу":target.startsWith("FILE:")?"файлу":"пункту"}<textarea id={target===fileTarget?editorId+"-comment":undefined} disabled={busy} maxLength={2000} rows={3} value={remarks[target]} onChange={e=>setRemarks(old=>({...old,[target]:e.target.value}))}/></label>
  <button type="button" disabled={busy} onClick={()=>removeRemark(target)}>Удалить замечание</button>
 </div>;
 const actions=(target:string,original:boolean,extra?:ReactNode)=><div className="actions review-item-actions">
  {original&&<button type="button" disabled={busy} onClick={()=>beginRemark(target)}>{Object.hasOwn(remarks,target)?"Замечание открыто":"＋ Замечание"}</button>}
  {canEdit&&<button type="button" disabled={busy} onClick={()=>toggle(target)}>{expanded.includes(target)?"Готово":"✎ Изменить"}</button>}
  {extra}
 </div>;
 const nodeView=(node:ArtifactNode,number?:string)=>{
  const original=base.nodes.some(n=>n.id===node.id),editing=expanded.includes(node.id);
  const added=!original,modified=changes.some(c=>c.target===node.id);
  return <section className={"review-node"+(modified?" review-modified":"")} key={node.id} id={editorId+"-"+node.id}>
   <div className="artifact-node-head"><strong>{number?number+". ":""}{node.title||"Новый пункт"}</strong><small title={node.id}>{labels[node.kind]??node.kind}{added?" · новый":modified?" · изменён":""}</small></div>
   {editing?<NodeEditor node={node} doc={doc} disabled={busy} change={patch=>change(editNodeFields(doc,node.id,patch))}/>:<>
    {node.kind==="TASK"&&<p className="muted">{roles[String(node.role)]??"Нет исполнителя"} · {artifactNames[String(node.artifactType)]??"Этап не выбран"}</p>}
    <Readable content={node.statement}/>{node.links.length>0&&<small>Связи: <Names ids={node.links}/></small>}
    {node.operationId&&<p className="tiny">operationId: {node.operationId}</p>}{node.file&&<p className="tiny">Файл: {node.file}</p>}
   </>}
   {actions(node.id,original,node.kind==="REQUIREMENT"&&canEdit&&doc.stepId==="requirements"?<button type="button" disabled={busy} onClick={()=>{const next=addCriterion(doc,node.id);change(next);setExpanded(old=>[...old,next.nodes.at(-1)!.id]);reveal(next.nodes.at(-1)!.id);}}>＋ Критерий</button>:null)}
   {remarkForm(node.id)}
   {added&&canEdit&&<button type="button" disabled={busy} onClick={()=>{const ids=new Set([node.id,...doc.nodes.filter(n=>n.kind==="CRITERION"&&!base.nodes.some(b=>b.id===n.id)&&n.links.includes(node.id)).map(n=>n.id)]);change({...doc,nodes:doc.nodes.filter(n=>!ids.has(n.id))});setExpanded(old=>old.filter(id=>!ids.has(id)));}}>Убрать новый пункт</button>}
  </section>;
 };
 return <section className="artifact-document review-workspace" aria-label="Ревью документа по пунктам">
  {over.map(row=><div key={row.id} className="notice">
   <strong>{row.id} · {row.title}</strong>
   <p>Формулировка содержит {row.size} символов − это больше ориентира для чтения. Сокращение необязательно.</p>
   <button type="button" disabled={busy||changed||Object.hasOwn(remarks,row.id)} onClick={()=>{
    setShowAll(true);setRemarks(old=>({...old,[row.id]:row.text}));reveal(row.id);
   }}>Подготовить замечание для сокращения</button>
   {Object.hasOwn(remarks,row.id)&&<p>Проверьте замечание и нажмите «Вернуть на доработку».</p>}
  </div>)}
  {summary?.(changed||hasRemarks)}
  {dialog}
  <div className="review-heading"><div><span className="eyebrow">{owner?"Ревью владельца документа":"Согласование документа"}</span><h2>{doc.title}</h2><p className="muted tiny">Несохранённые правки видны только вам.</p></div><div className="review-counts"><strong>{changes.length} правок</strong><strong>{comments.length} замечаний</strong></div></div>
  {doc.stepId==="implementation-plan"&&<p className="notice">Работ в плане · {doc.nodes.length}. Для каждой работы будет создана карточка Kaneo. Работы одного этапа принимаются вместе. Проверки без собственных карточек сохраняются.</p>}
  {pending&&<p className="muted">Зафиксируйте итоговые решения выше или отправьте документ на доработку. Для ручной доработки или отклонения добавьте замечание к документу.</p>}
  {canEdit&&model&&model.relationships.some(e=>[...e.description].length>500)&&<div className="notice">
   <strong>Описание длиннее 500 символов</strong>
   <ul>{model.relationships.map((e,i)=>[...e.description].length>500&&<li key={i}>{e.from} → {e.to} · {[...e.description].length}</li>)}</ul>
   {repair?<><p>Конец каждого длинного описания перейдёт в текст модели с указанием связи. Файл будет привязан. Проверьте изменения перед отправкой.</p>
    <button type="button" disabled={busy} onClick={()=>change(repair)}>Перенести подробности в текст модели</button></>:
    <p>Автоматический перенос невозможен. Откройте «Прикладная» и отредактируйте указанные связи.</p>}
  </div>}
  {canEdit&&!repair&&bound!==doc&&<div className="notice">
   Обнаружен файл модели без привязки к инженерным объектам. Содержимое файла сохранится.
   <button type="button" disabled={busy} onClick={()=>change(bound)}>Привязать architecture-model.json</button>
  </div>}
  {repairAvailable&&!changed&&!hasRemarks&&<div className="notice">
   <strong>Адресное исправление</strong>
   <p>Агент получит замечания валидатора и исправит только указанные места. Новую редакцию проверит валидатор. Согласование остаётся за вами.</p>
   <button type="button" disabled={busy||pending} onClick={()=>onSubmit("","REPAIR","")}>Исправить и проверить</button>
  </div>}
  {!!missing.length&&(!repairAvailable||hasRemarks)&&!changed&&<div className="notice">
   <strong>Исправление ссылок OpenAPI</strong>
   {!Object.hasOwn(remarks,apiTarget)?<button type="button" disabled={busy} onClick={()=>setRemarks(old=>({...old,[apiTarget]:referenceRemark(missing)}))}>Подготовить замечание к openapi.json</button>:
    <><p>Проверьте текст и нажмите «Вернуть на доработку».</p>{remarkForm(apiTarget)}</>}
  </div>}
  <div className="review-toolbar">
   {!signedOnly&&!changed&&<button className="primary" disabled={failed||pending||busy||hasRemarks||modelRaw!==undefined&&!model} onClick={()=>submitDecision("APPROVE")}>{priorChanges.length?"Подтвердить изменения":"Согласовать"}</button>}
   <button disabled={busy||changed||!readyRemarks} onClick={()=>submitDecision("REWORK")}>Вернуть на доработку</button>
   {canEdit&&changed&&<button className="primary" disabled={pending||busy||!!issue||hasRemarks} onClick={submitEdits}>Сохранить и согласовать после проверки</button>}
   <button disabled={busy||changed||!readyRemarks} onClick={()=>submitDecision("REJECT")}>Отклонить</button>
  </div>
  {targets&&<section className="notice"><strong>Повторно проверьте пункты в своей области</strong>
    <ul>{targets.pending.map(id=><li key={id}>{doc.nodes.find(n=>n.id===id)?.title??base.nodes.find(n=>n.id===id)?.title??
     (id.startsWith("FILE:")?id.slice(5):id.startsWith("DOCUMENT:")?"Общие сведения документа":"Удалённый пункт · "+id)}</li>)}</ul>
    <small>Без изменений · {targets.retained.length}. Решение относится ко всей вашей области текущей редакции.</small>
    {!priorChanges.length&&<button type="button" onClick={()=>setShowAll(v=>!v)}>{showAll?"Только на проверку":"Весь документ"}</button>}
   </section>}
  {priorChanges.length>0&&<section className="review-delta"><div className="panel-heading"><div><strong>Повторное согласование · {priorChanges.length} изменений</strong><p className="muted tiny">Сравнение с вашей последней явно согласованной редакцией. Подтверждение относится к текущей полной редакции и вашей области ответственности.</p></div><button onClick={()=>setShowAll(v=>!v)}>{showAll?"Только изменения":"Весь документ"}</button></div><ArtifactDiff before={previousApproved!} after={raw}/></section>}
  {canEdit&&addButton("review-add")}
  <p className="muted tiny">{canEdit?"Правки рядом с пунктами сохраняются дословно. Замечания передаются цифровому двойнику.":"На этой публикации доступно адресное замечание; прямые правки требуют маршрута BPMN v2."}</p>
  {changed&&hasRemarks&&<p className="notice">Правки и нерешённые замечания отправляются отдельными действиями. Удалите замечания для сохранения правок или отмените правки для возврата цифровому двойнику.</p>}
  {hasRemarks&&!readyRemarks&&<p className="notice error">Заполните замечания (до 2000 символов каждое, суммарно до 5600 с учётом формата).</p>}
  {issue&&<p className="notice error" role="alert">{issue}</p>}
  {changed&&<ChangePreview type={doc.stepId} changes={changes.map(c=>c.target)}/>}
  {changed&&<div className="actions"><button disabled={busy} onClick={discard}>Отменить все правки</button><details><summary>Посмотреть изменения перед отправкой ({changes.length})</summary><ArtifactDiff before={raw} after={draft}/></details></div>}
  {changed&&!owner&&<label>Причина ручной правки (необязательно)<textarea rows={2} maxLength={1000} disabled={busy} value={note} onChange={e=>setNote(e.target.value)}/></label>}
  {modelRaw!==undefined&&<>
   <ArchitectureModel raw={modelRaw} busy={busy} save={canEdit?value=>change({...doc,files:{...doc.files,[modelFile]:value}}):undefined}
    comment={!changed?commentModel:undefined}/>
   {remarkForm(fileTarget)}
  </>}
  {(!deltaOnly||[...changedIds].some(id=>id.startsWith("DOCUMENT:")))&&<section className="review-node">
   <h3>Описание и границы</h3>
   {expanded.includes("DOCUMENT")?<div className="review-inline-editor"><label>Название<input maxLength={200} disabled={busy} value={doc.title} onChange={e=>change({...doc,title:e.target.value})}/></label><label>Описание и открытые вопросы<textarea rows={4} maxLength={3000} disabled={busy} value={doc.summary} onChange={e=>change({...doc,summary:e.target.value})}/></label></div>:<Readable content={doc.summary}/>}
   {actions("DOCUMENT",true)}{remarkForm("DOCUMENT")}
  </section>}
  <ApiOverview doc={doc}/>
  {doc.stepId==="requirements"?<><h3>Требования и критерии приёмки</h3>{groups.groups.map((g,i)=>visibleGroup(g)?<article className="requirement-card" key={g.requirement.id}>{nodeView(g.requirement,String(i+1))}<div className="requirement-criteria"><h4>Критерии приёмки ({g.criteria.length})</h4>{g.criteria.map((n,j)=>nodeView(n,String(i+1)+"."+String(j+1)))}{!g.criteria.length&&<p className="notice error">Нет критерия приёмки.</p>}</div></article>:null)}{groups.remaining.filter(n=>visibleNode(n.id)).map(n=>nodeView(n))}</>:<><h3>Инженерные объекты</h3>{doc.nodes.map((n,i)=>visibleNode(n.id)?<article className="requirement-card" key={n.id}>{nodeView(n,String(i+1))}</article>:null)}</>}
  {canEdit&&addButton("review-add")}
  {Object.entries(doc.files).filter(([file])=>visibleNode("FILE:"+file)).map(([file,content])=><details className="review-node" key={file}><summary>{file===modelFile?"Технические данные · ":""}{file}</summary><FileSource name={file} value={content} disabled={busy} onChange={expanded.includes("FILE:"+file)?text=>change({...doc,files:{...doc.files,[file]:text}}):undefined}/>{actions("FILE:"+file,true)}{(file!==modelFile||modelRaw===undefined)&&!(missing.length&&!changed&&"FILE:"+file===apiTarget)&&remarkForm("FILE:"+file)}</details>)}
  <details className="artifact-technical"><summary>Исходная проверенная редакция (JSON)</summary><FileSource name="artifact.json" value={raw}/></details>
 </section>;
}
