import {artifactNames} from "./RuntimeRoute";
import {useEffect,useState} from "react";
import {api,errorText} from "../api";
import {SafeMarkdown} from "../Artifacts";
import {roleNames} from "../view-model";
import {listTeams,type Team} from "./authoring-api";

type Passport={role:string;contract:string;contractSha256:string;profile:string;modelRevision:string;modelSha256:string;reviewer:string};
type Catalog={projectRoles?:Record<string,{mission:string;version:string;outputs:string[]}>;teamId:string;executionProfile:string;roles:Passport[];teamContract:string;teamContractSha256:string};

export default function RoleWorkspace({token}:{token:string}){
 const [teams,setTeams]=useState<Team[]>([]),[team,setTeam]=useState(""),[data,setData]=useState<Catalog|null>(null);
 const [selected,setSelected]=useState(""),[error,setError]=useState(""),[revision,setRevision]=useState(0);
 useEffect(()=>{let alive=true;setError("");void listTeams(token).then(rows=>{if(alive){setTeams(rows);if(rows.length===1)setTeam(rows[0].id);}}).catch(e=>{if(alive)setError(errorText(e));});return()=>{alive=false;};},[token,revision]);
 useEffect(()=>{const controller=new AbortController();setData(null);setSelected("");if(team)void api<Catalog>(token,"/v1/bpmn/teams/"+encodeURIComponent(team)+"/roles",undefined,controller.signal).then(result=>{if(!controller.signal.aborted){setData(result);setSelected(result.roles[0]?.role??"");}}).catch(e=>{if(!controller.signal.aborted)setError(errorText(e));});return()=>controller.abort();},[token,team,revision]);
 const role=data?.roles.find(r=>r.role===selected);
 return <><header className="page-heading"><div><span className="eyebrow">Команда · фактическая конфигурация</span><h1>Цифровые двойники</h1><p>Паспорта, назначенные модели, человеческие роли и точные редакции, загруженные в текущий Runtime.</p></div><button onClick={()=>setRevision(x=>x+1)}>Обновить</button></header>
 {teams.length>1&&<label>Команда<select value={team} onChange={e=>{setError("");setTeam(e.target.value);}}><option value="">Выберите команду</option>{teams.map(t=><option key={t.id} value={t.id}>{t.name}</option>)}</select></label>}
 {error&&<p role="alert" className="notice error">{error}</p>}
 {!data&&!error&&<p className="muted">{team?"Загрузка фактических паспортов…":"Выберите доступную команду."}</p>}
 {data&&<><p className="notice">Текущий профиль: <span className="mono wrap">{data.executionProfile}</span>. Базовые инструкции действуют для всей команды. Профиль модели и дополнительную специализацию каждой роли оператор задаёт в разделе «Проекты».</p>
 {data.projectRoles&&<section className="panel"><h2>Паспорта для новых версий проектов</h2>
 <p>В проекте выбираются дополнительные навыки. Состав действующего запуска указан в его паспорте.</p>
 {Object.entries(data.projectRoles).sort(([a],[b])=>a.localeCompare(b)).map(([key,p])=><details key={key}>
 <summary>{key==="frontend"?"Фронтенд-разработчик · специализация разработчика":roleNames[key]??key} · Senior · v{p.version}</summary>
 <p>{p.mission}</p><small>Результаты · {p.outputs.map(k=>artifactNames[k]??k).join(", ")}</small></details>)}</section>}
 <h2>Базовые паспорта стенда и модели</h2>
 <div className="roles-grid">{data.roles.map(r=><article className="panel role-card" key={r.role}><div className="role-icon">◇</div><div><h3>{roleNames[r.role]??r.role}</h3><p className="tiny muted">Профиль: {r.profile}</p></div><p className="tiny">Согласующий: {r.reviewer}</p><p className="mono tiny wrap">Паспорт {r.contractSha256.slice(0,16)}…</p><button className={selected===r.role?"primary":""} onClick={()=>setSelected(r.role)}>Открыть паспорт</button></article>)}</div>
 {role&&<section className="panel"><div className="panel-heading"><h2>{roleNames[role.role]??role.role}</h2></div><dl><dt>SHA-256 паспорта</dt><dd className="mono wrap">{role.contractSha256}</dd><dt>Ревизия модели</dt><dd>{role.modelRevision}</dd><dt>SHA профиля модели</dt><dd className="mono wrap">{role.modelSha256}</dd></dl><SafeMarkdown content={role.contract}/></section>}
 <section className="panel"><details><summary>Общий командный контракт</summary><p className="mono tiny wrap">{data.teamContractSha256}</p><SafeMarkdown content={data.teamContract}/></details></section></>}
 </>;
}
