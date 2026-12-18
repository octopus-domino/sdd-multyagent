import {useEffect,useState} from "react";
import type {AuthoringConnection} from "./authoring-api";
import {readPractice,type Directory} from "./practice-api";
import {artifactNames,roles} from "./RuntimeRoute";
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
   {!!d.decisions?.length&&<details><summary>Правила DMN · {d.decisions.length}</summary>{d.decisions.map(r=><p key={r.id}>{r.id} · {artifactNames[r.stage]??r.stage} · {r.phase} · {r.risk} · {r.change} → {r.generation} · {r.review} · {r.reuse} · {r.check} · {r.method}</p>)}</details>}
   {!d.decisions?.length&&!d.rules&&!Object.keys(d.roles).length&&!Object.keys(d.instructions).length&&!d.disabled.length&&!d.skills.length&&<p>Стандартные настройки команды.</p>}
 </div>;
}
