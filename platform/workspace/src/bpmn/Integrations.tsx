import {useEffect,useState} from "react";
import {errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import {catalog,type Catalog} from "./project-api";
import ProjectWorkspace from "./ProjectWorkspace";
import {IntegrationChecks} from "./IntegrationChecks";

export default function Integrations({connection:c,onClose}:{connection:AuthoringConnection;onClose:()=>void}){
 const [data,setData]=useState<Catalog>(),[id,choose]=useState(""),[edit,setEdit]=useState(false);
 const [error,setError]=useState(""),[reload,retry]=useState(0);
 useEffect(()=>{
  let live=true;
  setData(undefined);setError("");
  catalog(c).then(d=>{if(live){setData(d);choose(old=>d.projects.some(r=>r.id===old)?old:d.projects[0]?.id??"");}})
   .catch(e=>{if(live)setError(errorText(e));});
  return()=>{live=false;};
 },[c.token,c.team.id,reload]);
 const project=data?.projects.find(p=>p.id===id);
 if(edit&&project)return <ProjectWorkspace connection={c} initialEdit={project} onClose={()=>{setEdit(false);retry(n=>n+1);}}/>;
 return <section className="integrations">
  <header className="page-heading"><div><button onClick={onClose}>← Команды</button><h1>Подключения и интеграции</h1>
   <p>{c.team.name} · Параметры взяты из паспорта проекта. Ключи подключений хранятся отдельно.</p></div></header>
  {error?<p role="alert">{error} <button onClick={()=>retry(n=>n+1)}>Повторить</button></p>:!data?<p>Загружаем паспорта…</p>:<>
   <div className="integration-bar"><label>Паспорт проекта
    <select value={id} onChange={e=>choose(e.target.value)}>
     {data.projects.map(p=><option key={p.id} value={p.id}>{p.settings.name} · версия {p.version}</option>)}
     <option value="">Базовые настройки стенда</option>
    </select></label>
    {project&&<button onClick={()=>setEdit(true)}>Настроить паспорт</button>}
   </div>
   <IntegrationChecks key={id+"-"+project?.version} c={c} settings={project?.settings??data.defaults} target={project?{projectId:id,version:project.version}:{}}/>
  </>}
 </section>;
}
