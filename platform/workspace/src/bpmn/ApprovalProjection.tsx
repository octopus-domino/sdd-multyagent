import {useEffect,useState} from "react";
import {api,errorText} from "../api";
import {roles} from "./catalog";
import {listDrafts,type AuthoringConnection,type ServerDraft} from "./authoring-api";
export type EditTarget={draftId:string;activityId:string;version:number};
type Step={activityId:string;name:string;role:string;operation:string;artifact:string;approvalScope?:string;next:{label:string;targetId:string;targetName:string}[]};
type View={draftId:string;groupId:string;name:string;version:number;sha256:string;steps:Step[]};
export default function ApprovalProjection({connection,onEdit,onProcesses}:{connection:AuthoringConnection;onEdit:(target:EditTarget)=>void;onProcesses:()=>void}){
 const [roots,setRoots]=useState<ServerDraft[]>([]),[group,setGroup]=useState(""),[rows,setRows]=useState<View[]>([]),[error,setError]=useState(""),[busy,setBusy]=useState(true),[refresh,setRefresh]=useState(0);
 useEffect(()=>{let alive=true;setBusy(true);setError("");void listDrafts(connection).then(items=>{if(!alive)return;const packs=items.filter(d=>d.id===d.groupId);setRoots(packs);setGroup(old=>packs.some(p=>p.id===old)?old:packs.length===1?packs[0].id:"");}).catch(e=>{if(alive)setError(errorText(e));}).finally(()=>{if(alive)setBusy(false);});return()=>{alive=false;};},[connection.token,connection.team.id,refresh]);
 useEffect(()=>{if(!group){setRows([]);return;}let alive=true;setRows([]);setBusy(true);void api<View[]>(connection.token,"/v1/bpmn/teams/"+encodeURIComponent(connection.team.id)+"/packages/"+encodeURIComponent(group)+"/approvals").then(x=>{if(alive)setRows(x);}).catch(e=>{if(alive)setError(errorText(e));}).finally(()=>{if(alive)setBusy(false);});return()=>{alive=false;};},[connection.token,connection.team.id,group,refresh]);
 const role=(id:string)=>roles.find(([key])=>key===id)?.[1]??(id||"Не назначена");
 return <section><header className="page-heading"><div><span className="eyebrow">{connection.team.name} · BPMN</span><h1>Настройки согласований</h1><p>Ревью и решения из сохранённых схем выбранного пакета. Для изменения откройте нужный шаг BPMN.</p></div><div className="actions"><button onClick={()=>setRefresh(x=>x+1)} disabled={busy}>Обновить</button><button onClick={onProcesses}>К процессам</button></div></header>
 <p className="notice">Показаны черновики команды, не активная политика исполнения. Уже опубликованные экземпляры сохраняют свою редакцию. Здесь нет отдельной редактируемой матрицы.</p>
 {error&&<p role="alert" className="notice error">{error}</p>}
 <label>Пакет процессов<select disabled={busy} value={group} onChange={e=>setGroup(e.target.value)}><option value="">Выберите процесс</option>{roots.map(d=><option key={d.id} value={d.id}>{d.name}</option>)}</select></label>
 {!roots.length&&!busy&&<p>Создайте копию полного процесса команды в библиотеке.</p>}
 {busy?<p>Получаем настройки BPMN…</p>:group&&rows.every(r=>!r.steps.length)?<p>В этом пакете пока нет шагов согласования.</p>:rows.filter(r=>r.steps.length).map(row=><section className="panel" key={row.draftId}><div className="panel-heading"><h2>{row.name}</h2><small>Редакция {row.version}</small></div><div className="table-scroll"><table><thead><tr><th>Шаг</th><th>Ответственная роль</th><th>Область согласования</th><th>Переходы по схеме</th><th/></tr></thead><tbody>{row.steps.map(step=><tr key={step.activityId}><td><strong>{step.name||"Без названия"}</strong><small>{step.operation==="human.review"?"Ревью и правки":"Решение человека"}</small></td><td>{role(step.role)}</td><td>{step.approvalScope==="ALL"?"Весь документ":step.approvalScope||"Точная редакция · прежний маршрут"}</td><td>{step.next.map((n,i)=><div key={i}>{n.label}: {n.targetName||"Без названия"}</div>)}</td><td><button disabled={!connection.team.editable} onClick={()=>onEdit({draftId:row.draftId,activityId:step.activityId,version:row.version})}>Править BPMN →</button></td></tr>)}</tbody></table></div></section>)}
 </section>;
}
