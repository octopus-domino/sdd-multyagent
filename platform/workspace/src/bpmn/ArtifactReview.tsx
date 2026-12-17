import {ChangeTable} from "./FormalView";
import {readableFeedback} from "./decision-model";
import {Names,Readable as SafeMarkdown} from "./GraphReader";
import {documentDiff,parseArtifact,parseRemarks,parseHumanEditRef,remarkFeedback,type Remark,type ArtifactNode} from "./artifact-document";

export function FeedbackEditor({raw,feedback,onChange,disabled=false}:{raw:string;feedback:string;onChange:(raw:string)=>void;disabled?:boolean}){
 const doc=parseArtifact(raw),parsed=parseRemarks(feedback);
 const rows:Remark[]=parsed?.remarks??[{target:"DOCUMENT",text:feedback}];
 const targets=[{key:"DOCUMENT",label:"Документ целиком"},...(doc?.nodes.map(n=>({key:n.id,label:n.title+" · "+n.id}))??[]),
   ...Object.keys(doc?.files??{}).map(f=>({key:"FILE:"+f,label:"Файл: "+f}))];
 const update=(i:number,patch:Partial<Remark>)=>onChange(remarkFeedback(rows.map((r,j)=>i===j?{...r,...patch}:r)));
 return <section className="artifact-document"><h3>Замечания к редакции</h3><p className="muted tiny">Выберите конкретные пункты или файл. Неуказанные части останутся неизменными. «Документ целиком» допускает общую доработку.</p>
 {rows.map((r,i)=><div className="requirement-card" key={i}><label>Пункт<select disabled={disabled} value={r.target} onChange={e=>update(i,{target:e.target.value,text:r.text.replace(/^\[FULL_REWRITE\] ?/,"")})}>{targets.map(t=><option key={t.key} value={t.key} disabled={rows.some((other,j)=>j!==i&&other.target===t.key)}>{t.label}</option>)}</select></label>
 <label>Что исправить<textarea disabled={disabled} maxLength={2000} rows={3} value={r.text} onChange={e=>update(i,{text:e.target.value})}/></label>
 {r.target.startsWith("FILE:")&&<label><input type="checkbox" disabled={disabled||(!r.text.startsWith("[FULL_REWRITE]")&&(!r.text.trim()||r.text.length>1985))}
    checked={r.text.startsWith("[FULL_REWRITE]")} onChange={e=>update(i,{text:e.target.checked?"[FULL_REWRITE] "+r.text:r.text.replace(/^\[FULL_REWRITE\] ?/,"")})}/>
    Разрешаю полную замену этого файла только для этой редакции. Укажите причину в замечании.</label>}
  {rows.length>1&&<button type="button" disabled={disabled} onClick={()=>onChange(remarkFeedback(rows.filter((_,j)=>j!==i)))}>Удалить замечание</button>}</div>)}
 <button type="button" disabled={disabled||rows.length>=20||!targets.some(t=>!rows.some(r=>r.target===t.key))} onClick={()=>{const target=targets.find(t=>!rows.some(r=>r.target===t.key));if(target)onChange(remarkFeedback([...rows,{target:target.key,text:""}]));}}>+ Замечание к другому пункту</button>
 </section>;
}
export function FeedbackView({feedback}:{feedback:string}){
 const parsed=parseRemarks(feedback),humanEdit=parseHumanEditRef(feedback);
 if(humanEdit)return <section className="artifact-document"><h3>Точные человеческие правки</h3><p>Автор: {humanEdit.role} · {humanEdit.actor}</p><p>Применение новой редакции без генерации моделью.</p>{humanEdit.note&&<SafeMarkdown content={humanEdit.note}/>}<details className="artifact-technical"><summary>Контрольные суммы</summary><p className="mono wrap">{humanEdit.baseSha256}</p><p className="mono wrap">{humanEdit.artifactSha256}</p></details></section>;
 return <section className="artifact-document"><h3>Замечания к доработке</h3>{parsed?<>{parsed.role&&<p className="muted tiny">Инициатор: {parsed.role} · {parsed.actor}</p>}{parsed.remarks.map((r,i)=><article className="requirement-card" key={i}><strong>{r.target==="DOCUMENT"?"Документ целиком":r.target}</strong><SafeMarkdown content={r.text}/></article>)}</>:<SafeMarkdown content={readableFeedback(feedback)}/>}</section>;
}
function Value({value}:{value:unknown}){
 if(value===undefined)return <span className="muted">Отсутствовал</span>;
 if(typeof value==="string")return <pre className="diff-text">{value}</pre>;
 if(value&&typeof value==="object"&&"statement" in value){
  const n=value as ArtifactNode;return <><strong>{n.title}</strong><SafeMarkdown content={n.statement}/><small>Связи: {n.links.length?<Names ids={n.links}/>:"—"}</small>
  {n.file&&<p className="tiny">Файл: {n.file}</p>}{n.operationId&&<p className="tiny">operationId: {n.operationId}</p>}
  {typeof n.role==="string"&&<p className="tiny">Роль: {n.role}</p>}{typeof n.artifactType==="string"&&<p className="tiny">Артефакт: {n.artifactType}</p>}</>;
 }
 return <pre>{JSON.stringify(value,null,2)}</pre>;
}
export function ArtifactDiff({before,after}:{before:string;after:string}){
 const a=parseArtifact(before),b=parseArtifact(after);
 if(!a||!b||a.stepId!==b.stepId)return null;
 const changes=documentDiff(a,b);
 return <section className="artifact-document artifact-diff"><div className="panel-heading"><h3>Что изменилось</h3><span>{changes.length} изменений</span></div>
 <p className="muted tiny">Сравнение по стабильным ID, включая поля документа, связи и файлы. Неизменённые пункты не дублируются.</p>
 <ChangeTable before={a} after={b} roots={changes.map(c=>c.target)}/>
 {!changes.length?<p>Содержимое совпадает.</p>:changes.map(change=><article className="requirement-card" key={change.target}><div className="artifact-node-head"><strong>{change.title}</strong><small>{change.target} · {change.kind==="ADDED"?"Добавлено":change.kind==="REMOVED"?"Удалено":"Изменено"}</small></div>
 <div className="artifact-diff-grid"><div className="diff-before"><h4>До</h4><Value value={change.before}/></div><div className="diff-after"><h4>После</h4><Value value={change.after}/></div></div></article>)}
 </section>;
}

type PlanRow={role:string;scope:string;state:string;sourceTaskId:string;actor:string;retainedParts:string[];pendingParts:string[]};
const names:Record<string,string>={analyst:"Аналитик",architect:"Архитектор",lead:"ИТ-лид",developer:"Разработчик",peer:"Независимый разработчик",qa:"QA",sdet:"SDET",devops:"DevOps",operations:"Сопровождение",security:"Безопасность",product:"Владелец продукта"};
const states:Record<string,string>={APPROVED:"Подтверждено",CARRIED:"Область не изменилась",CHANGED:"Нужно согласовать изменения",REQUIRED:"Ожидает решения"};
export function ApprovalPlanView({plan}:{plan:unknown}){
 if(!plan||typeof plan!=="object"||!("roles" in plan)||!Array.isArray(plan.roles))return null;
 const rows=plan.roles as PlanRow[];
 const initiator="initiator" in plan&&typeof plan.initiator==="string"?plan.initiator:"";
 const next="nextRole" in plan&&typeof plan.nextRole==="string"?plan.nextRole:"";
 return <section className="artifact-document"><h3>План согласований по редакции</h3>
 {initiator&&<p>Инициатор возврата: <strong>{names[initiator]??initiator}</strong></p>}
 <p>Следующее решение: <strong>{next==="COMPLETE"?"Все области подтверждены":names[next.toLowerCase()]??next}</strong></p>
 <div className="table-scroll"><table><thead><tr><th>Роль</th><th>Область</th><th>Решение</th></tr></thead><tbody>
 {rows.map(r=><tr key={r.role}><td>{names[r.role]??r.role}</td><td>{r.scope==="ALL"?"Весь документ":r.scope}</td><td>{states[r.state]??r.state}
 {r.retainedParts.length>0&&<details><summary>Сохранено пунктов: {r.retainedParts.length}</summary><Names ids={r.retainedParts}/></details>}
 {r.pendingParts.length>0&&<details><summary>Требуют решения: {r.pendingParts.length}</summary><Names ids={r.pendingParts}/></details>}</td></tr>)}</tbody></table></div>
 <p className="muted tiny">Переносится только подтверждение идентичной области и неизменных зависимостей. Это не новое решение от имени человека.</p></section>;
}
