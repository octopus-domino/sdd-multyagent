import {StageModel,EditStatement} from "./FormalView";
import {FileSource} from "./FileSource";
import {ApiOverview} from "./ApiOverview";
import {ArchitectureModel} from "./ArchitectureModel";
import {modelFile} from "./architecture-model";
import {Names,Readable} from "./GraphReader";
import {parseArtifact,requirementGroups,changeNode,addRequirement,addCriterion,artifactIssue,type ArtifactDocument as Doc,type ArtifactNode} from "./artifact-document";
const labels:Record<string,string>={REQUIREMENT:"Требование",CRITERION:"Критерий приёмки",ADR:"Архитектурное решение",ARCH_MODEL:"Архитектурная модель",INTERFACE:"Интерфейс",SCENARIO:"Тестовый сценарий",TASK:"Задача",IMPLEMENTATION:"Реализация",CONTRACT_TEST:"Контрактная проверка",AUTOTEST:"Автотест",REVIEW:"Ревью",DEPLOYMENT:"Поставка",RUNBOOK:"Инструкция"};
function NodeView({node,number}:{node:ArtifactNode;number?:string}){
 return <div className="artifact-node"><div className="artifact-node-head"><strong title={node.id}>{number?number+". ":""}{node.title}</strong></div><Readable content={node.statement}/>{node.links.length>0&&<small className="muted">Связи: <Names ids={node.links}/></small>}{node.operationId&&<p className="tiny">Операция API: {node.operationId}</p>}{node.file&&<p className="tiny mono wrap">{node.file}</p>}</div>;
}
export function ArtifactDocument({raw,heading="Артефакт",status}:{raw:string;heading?:string;status?:string}){
 const doc=parseArtifact(raw);
 if(!doc)return <section className="artifact-document"><p className="notice error">Не удалось открыть структурированный документ. Это не подтверждённая спецификация.</p><details><summary>Исходный текст</summary><pre>{raw}</pre></details></section>;
 const {groups,remaining}=requirementGroups(doc);
 return <section className="artifact-document"><div className="artifact-doc-heading"><span className="eyebrow">{heading}{status?" · "+status:""}</span><h2>{doc.title}</h2><p className="muted tiny">{doc.nodes.length} инженерных объектов · схема {doc.schemaVersion}</p></div><details><summary>Описание редакции</summary><Readable content={doc.summary}/></details>
  <StageModel doc={doc}/><ApiOverview doc={doc}/>{doc.stepId==="architecture-model"&&doc.files[modelFile]!==undefined&&<ArchitectureModel raw={doc.files[modelFile]}/>}
 <details><summary>Все формулировки и критерии</summary>
 {doc.stepId==="requirements"?<><h3>Требования и критерии приёмки</h3>{groups.map(({requirement,criteria},i)=><article className="requirement-card" key={requirement.id}><NodeView node={requirement} number={String(i+1)}/><div className="requirement-criteria"><h4>Критерии приёмки ({criteria.length})</h4>{criteria.map((criterion,j)=><NodeView node={criterion} key={criterion.id} number={String(i+1)+"."+String(j+1)}/>)}{!criteria.length&&<p className="notice error">Критерий приёмки отсутствует.</p>}</div></article>)}{remaining.length>0&&<><h3>Несвязанные объекты</h3>{remaining.map(n=><NodeView key={n.id} node={n}/>)}</>}</>:<><h3>Инженерные объекты и связи</h3>{doc.nodes.map(n=><article className="requirement-card" key={n.id}><span className="eyebrow">{labels[n.kind]??n.kind}</span><NodeView node={n}/></article>)}</>}
 </details>
 {Object.entries(doc.files).map(([name,value])=><details className="source-item" key={name}><summary>{name}</summary><FileSource name={name} value={value}/></details>)}
 <details className="artifact-technical"><summary>Исходный JSON и идентификаторы</summary><FileSource name="artifact.json" value={raw}/></details></section>;
}
export function ArtifactDocumentEditor({raw,onChange,disabled=false,expectedType}:{raw:string;onChange:(raw:string)=>void;disabled?:boolean;expectedType:string}){
 const doc=parseArtifact(raw);
 if(!doc||doc.stepId!==expectedType)return <><p className="notice">Структурированная форма недоступна для этого содержимого. Заполните документ в соответствии с контрактом артефакта.</p><label>Исходный документ (JSON)<textarea disabled={disabled} rows={10} value={raw} onChange={e=>onChange(e.target.value)}/></label></>;
 const commit=(next:Doc)=>onChange(JSON.stringify(next));
 const issue=artifactIssue(doc);
 const editNode=(n:ArtifactNode)=> <div className="artifact-edit-node" key={n.id}><span className="eyebrow">{labels[n.kind]??n.kind} · {n.id}</span><label>Название<input disabled={disabled} value={n.title} onChange={e=>commit(changeNode(doc,n.id,{title:e.target.value}))}/></label><EditStatement n={n} disabled={disabled} update={statement=>commit(changeNode(doc,n.id,{statement}))}/>{n.kind==="CRITERION"&&<details><summary>Связанные требования</summary>{doc.nodes.filter(r=>r.kind==="REQUIREMENT").map(r=><label className="check" key={r.id}><input disabled={disabled} type="checkbox" checked={n.links.includes(r.id)} onChange={e=>commit(changeNode(doc,n.id,{links:e.target.checked?[...n.links,r.id]:n.links.filter(id=>id!==r.id)}))}/>{r.title||r.id}</label>)}</details>}</div>;
 const {groups,remaining}=requirementGroups(doc);
 return <section className="artifact-document"><h2>Редактор документа</h2><p className="muted">Изменения попадут в процесс только после явного решения. ID существующих объектов сохраняются.</p><label>Название<input disabled={disabled} value={doc.title} onChange={e=>commit({...doc,title:e.target.value})}/></label><label>Описание и открытые вопросы<textarea disabled={disabled} rows={4} value={doc.summary} onChange={e=>commit({...doc,summary:e.target.value})}/></label>
 {doc.stepId==="requirements"?<>{groups.map(g=><article className="requirement-card" key={g.requirement.id}>{editNode(g.requirement)}<div className="requirement-criteria">{g.criteria.map(editNode)}<button type="button" disabled={disabled} onClick={()=>commit(addCriterion(doc,g.requirement.id))}>+ Добавить критерий</button></div></article>)}{remaining.map(editNode)}<button type="button" disabled={disabled||doc.nodes.length>126} onClick={()=>commit(addRequirement(doc))}>+ Требование и критерий</button></>:doc.nodes.map(editNode)}
 {Object.entries(doc.files).map(([name,value])=><details className="source-item" key={name}><summary>{name}</summary><FileSource name={name} disabled={disabled} value={value} onChange={text=>commit({...doc,files:{...doc.files,[name]:text}})}/></details>)}
 {issue&&<p className="notice error">{issue}</p>}<p className="tiny muted">Размер JSON: {raw.length} символов. Формальная проверка выполняется сервером отдельным шагом.</p></section>;
}
