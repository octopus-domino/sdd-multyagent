import {useState} from "react";
import ProcessWorkspace from "./ProcessWorkspace";
type Section="runtime"|"processes"|"approvals";
const menu:Record<Section,string>={runtime:"Задачи и исполнение",processes:"Процессы BPMN",approvals:"Настройки согласований"};
/** Shared Team Workspace surface for the BPMN cutover profile and the isolated integration pilot. */
export default function TeamProcessShell({token,identity,onLogout,initial="runtime"}:{token:string;identity:{id:string;scope:string;permissions:string[]};onLogout:()=>void;initial?:Section}){
 const [section,setSection]=useState<Section>(initial);
 function navigate(next:Section){if(next===section)return;if(section==="processes"&&!window.confirm("Перейти в другой раздел? Сохраните изменения схемы перед переходом."))return;setSection(next);}
 return <div className="shell"><aside className="sidebar"><div className="brand"><div className="brand-mark">SDD</div><div><strong>Team Workspace</strong><small>Процессы команды</small></div></div><div className="sidebar-label">РАБОЧЕЕ ПРОСТРАНСТВО</div><nav>{(Object.keys(menu) as Section[]).map(key=><button key={key} className={section===key?"nav-active":""} onClick={()=>navigate(key)}><span className="nav-icon">{key==="runtime"?"▤":key==="processes"?"↗":"✓"}</span>{menu[key]}</button>)}</nav><div className="sidebar-footer"><p>Управление через BPMN</p><small>Истории и предметные задачи — Kaneo.<br/>Старый процесс не используется для новых запусков.</small></div></aside><div className="workspace"><header className="topbar"><span>{menu[section]}</span><div className="identity"><span className="scope">{identity.scope}</span><strong>{identity.id}</strong><button onClick={()=>{if(section!=="processes"||window.confirm("Сохраните изменения перед выходом. Выйти?"))onLogout();}}>Выйти</button></div></header><main><ProcessWorkspace key={section} token={token} initialMode={section}/></main></div></div>;
}
