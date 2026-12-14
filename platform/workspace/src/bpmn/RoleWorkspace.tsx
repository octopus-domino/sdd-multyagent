import {PracticeEditor} from "./PracticeEditor";
import {useEffect,useState} from "react";
import {api,errorText} from "../api";
import {SafeMarkdown} from "../Artifacts";
import {roleNames} from "../view-model";
import {listTeams,type Team} from "./authoring-api";
import {artifactNames} from "./RuntimeRoute";
import "./role-catalog.css";

type Passport={
  role:string;version:string;contract:string;contractSha256:string;outputs:string[];
  profile:string;modelRevision:string;modelSha256:string;reviewer:string;
};
type Catalog={roles:Passport[];teamContract:string;teamContractSha256:string};
const names:Record<string,string>={...roleNames,analyst:"Системный и бизнес-аналитик",developer:"Бэкенд-разработчик",
  frontend:"Фронтенд-разработчик",sdet:"Автоматизация тестирования",qa:"Инженер по качеству",operations:"Инженер сопровождения"};
const order=["analyst","architect","lead","developer","frontend","qa","sdet","devops","operations"];

export default function RoleWorkspace({token,editable=false}:{token:string;editable?:boolean}){
 const [teams,setTeams]=useState<Team[]>([]),[team,setTeam]=useState(""),[data,setData]=useState<Catalog|null>(null);
 const [selected,setSelected]=useState("analyst"),[error,setError]=useState(""),[revision,setRevision]=useState(0);
 useEffect(()=>{
   let alive=true;
   setError("");setData(null);
   void listTeams(token).then(rows=>{
     if(!alive)return;
     setTeams(rows);
     setTeam(prev=>rows.some(t=>t.id===prev)?prev:rows.length===1?rows[0].id:"");
   }).catch(e=>{if(alive)setError(errorText(e));});
   return()=>{alive=false;};
 },[token,revision]);
 useEffect(()=>{
   const controller=new AbortController();
   setData(null);
   if(team)void api<Catalog>(token,"/v1/bpmn/teams/"+encodeURIComponent(team)+"/roles",undefined,controller.signal)
     .then(result=>{if(!controller.signal.aborted)setData(result);})
     .catch(e=>{if(!controller.signal.aborted)setError(errorText(e));});
   return()=>controller.abort();
 },[token,team,revision]);
 const rows=[...(data?.roles??[])].sort((a,b)=>order.indexOf(a.role)-order.indexOf(b.role));
 const role=rows.find(r=>r.role===selected)??rows[0];
 return <div className="role-catalog">
   <header className="page-heading">
     <div><span className="eyebrow">Команда</span><h1>Цифровые двойники</h1>
     <p>Профессиональные паспорта команды. Навыки и специализацию для конкретного проекта можно выбрать в разделе «Проекты».</p></div>
     <button onClick={()=>setRevision(x=>x+1)}>Обновить</button>
   </header>
   {teams.length>1&&<label>Команда<select value={team} onChange={e=>{setError("");setTeam(e.target.value);}}>
     <option value="">Выберите команду</option>{teams.map(t=><option key={t.id} value={t.id}>{t.name}</option>)}
   </select></label>}
   {error&&<p role="alert" className="notice error">{error}</p>}
   {!data&&!error&&<p className="muted">{team?"Загрузка паспортов…":"Выберите доступную команду."}</p>}
   {data&&role&&<>
     <div className="passport-reader">
       <nav aria-label="Профессиональные роли">
         {rows.map(r=><button type="button" key={r.role} aria-pressed={r.role===role.role}
           onClick={()=>setSelected(r.role)}>{names[r.role]??r.role}</button>)}
       </nav>
       <label className="role-picker">Паспорт роли<select value={role.role} onChange={e=>setSelected(e.target.value)}>
         {rows.map(r=><option key={r.role} value={r.role}>{names[r.role]??r.role}</option>)}
       </select></label>
       <div style={{minWidth:0}}><article key={role.role} className="panel" aria-label={names[role.role]??role.role}>
         <details><summary>Стандарт роли · v{role.version}</summary><SafeMarkdown content={role.contract}/></details>
         <h2>Результаты работы</h2>
         <p>{role.outputs.map(key=>artifactNames[key]??key).join(" · ")}</p>
         {role.role==="frontend"&&<p className="notice">В проекте подключается как специализация разработчика. Использует его модель и согласующего.</p>}
         <details><summary>Назначения и технические данные</summary>
          <dl><dt>Согласующий</dt><dd>{role.reviewer}</dd><dt>Модель</dt><dd>{role.profile} · {role.modelRevision}</dd>
          <dt>SHA-256 паспорта</dt><dd className="mono">{role.contractSha256}</dd>
          <dt>SHA-256 профиля модели</dt><dd className="mono">{role.modelSha256}</dd></dl>
         </details>
       </article>
         <PracticeEditor contract={role.contract} key={team} token={token} team={team} role={role.role} editable={editable}/></div>
     </div>
     <details className="panel"><summary>Общие правила команды</summary><SafeMarkdown content={data.teamContract}/></details>
   </>}
 </div>;
}
