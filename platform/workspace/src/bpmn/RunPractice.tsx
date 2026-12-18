import {useEffect,useState} from "react";
import type {AuthoringConnection} from "./authoring-api";
import {readPractice,type Directory} from "./practice-api";
import {artifactNames,roles} from "./RuntimeRoute";
import {labels} from "./decisions";
import {errorText} from "../api";

export function RunPractice({connection,version}:{connection:AuthoringConnection;version:number}){
 const [result,set]=useState<Directory>(),[error,fail]=useState("");
 useEffect(()=>{
   const c=new AbortController();
   void readPractice(connection.token,connection.team.id,version,c.signal).then(data=>{
     if(!c.signal.aborted)set(data);
   }).catch(e=>{if(!c.signal.aborted)fail(errorText(e));});
   return ()=>c.abort();
 },[connection.token,connection.team.id,version]);
 if(!result)return <p>{error||"Загрузка настроек…"}</p>;
 const {revision:r}=result,d=r.document;
 return <div>
   <small>{r.actor} · {new Date(r.createdAt).toLocaleString("ru-RU")}</small>
   {d.rules&&<p><b>Правила команды</b><br/>{d.rules}</p>}
   {Object.entries(d.roles).map(([id,text])=><p key={id}><b>{roles[id]??id}</b><br/>{text}</p>)}
   {Object.entries(d.instructions).map(([id,text])=><p key={id}><b>{artifactNames[id]??id}</b><br/>{text}</p>)}
   {d.disabled.length>0&&<p>Отключено в команде · {d.disabled.join(", ")}</p>}
   {d.skills.map((s,i)=><p key={i}><b>{roles[s.role]??s.role} · {artifactNames[s.stage]??"Все этапы"} · {s.name}{!s.enabled&&" · отключён"}</b><br/>{s.instruction}</p>)}
   {Object.entries(d.riskFloors??{}).map(([k,v])=>{const [stage,change]=k.split("/");return <p key={k}>Минимальный риск · {artifactNames[stage]} · {labels[change]} → {labels[v]}</p>;})}
   {Object.entries(d.benchmarks??{}).map(([k,v])=>{const [stage,risk]=k.split("/");return <p key={k}>
    Выбор по испытаниям · {artifactNames[stage]} · {labels[risk]} · {v.samples.length} профилей · минимум {v.minimumPassed} из {v.cases} · до {v.memoryMiB} МиБ и {v.maxMillis} мс</p>;})}
   {Object.entries(d.riskModels??{}).map(([k,v])=>{const [stage,risk]=k.split("/");return <p key={k}>Профиль · {artifactNames[stage]} · {labels[risk]} → {roles[v]}</p>;})}
   {!!d.decisions?.length&&<details><summary>Правила DMN · {d.hitPolicy??"FIRST"} · {d.decisions.length}</summary>{d.decisions.map(r=><p key={r.id}>{r.id} · {artifactNames[r.stage]??r.stage} · {r.phase} · {r.risk} · {r.change} → {r.generation} · {r.review} · {r.reuse} · {r.check} · {r.method}</p>)}</details>}
   {!Object.keys(d.riskModels??{}).length&&!Object.keys(d.riskFloors??{}).length&&!d.decisions?.length&&!d.rules&&!Object.keys(d.roles).length&&!Object.keys(d.instructions).length&&!d.disabled.length&&!d.skills.length&&<p>Стандартные настройки команды.</p>}
 </div>;
}
