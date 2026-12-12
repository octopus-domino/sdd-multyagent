import {useState} from "react";
import {errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import {publishDocument,type Detail,type ArtifactRevisionView} from "./runtime-api";
import {ArtifactDocument} from "./ArtifactDocument";
import {artifactNames} from "./RuntimeRoute";
import {artifactStates} from "./StoryContextPanel";

function download(raw:string,name:string){
 const url=URL.createObjectURL(new Blob([raw],{type:"application/json"}));
 const a=document.createElement("a");
 a.href=url;
 a.download=name;
 a.click();
 setTimeout(()=>URL.revokeObjectURL(url),1000);
}
function GitDocument({view,connection,id,editable}:{view:ArtifactRevisionView;connection:AuthoringConnection;id:string;editable:boolean}){
 const [saved,setSaved]=useState<unknown>();
 const [busy,setBusy]=useState(false),[error,setError]=useState("");
 const r=view.revision;
 const receipt=saved??view.controls.find(c=>c.evidence.gitDocument)?.evidence.gitDocument;
 if(receipt&&typeof receipt==="object"&&"url" in receipt&&typeof receipt.url==="string"&&
    "sha256" in receipt&&receipt.sha256===r.sha256&&/^https:\/\/github\.com\/[\w.-]+\/[\w.-]+\/blob\/[a-f0-9]{40}\/docs\/[a-z-]+\/[a-f0-9]{64}\/README\.md$/.test(receipt.url)
    &&receipt.url.endsWith("/docs/"+r.type+"/"+r.sha256+"/README.md"))
  return <a target="_blank" rel="noreferrer" href={receipt.url}>Открыть в GitHub ↗</a>;
 if(view.status!=="PUBLISHED")return null;
 if(!editable)return <small>Публикацию в GitHub может проверить оператор.</small>;
 async function publish(){
  setError("");setBusy(true);
  try{setSaved(await publishDocument(connection,id,r.id));}
  catch(e){setError(errorText(e));}finally{setBusy(false);}
 }
 return <><button disabled={busy} onClick={publish}>{busy?"Проверяем GitHub…":"Найти или опубликовать в GitHub"}</button>
 {error&&<p className="notice error" role="alert">{error} Согласование сохранено. После устранения причины повторите публикацию.</p>}</>;
}
export function RunDocuments({detail,connection,editable}:{detail:Detail;connection:AuthoringConnection;editable:boolean}){
 const [selected,select]=useState<Record<string,string>>({});
 const groups=new Map<string,ArtifactRevisionView[]>();
 for(const view of detail.artifacts??[]){
  const type=view.revision.type;
  groups.set(type,[...(groups.get(type)??[]),view]);
 }
 if(!groups.size)return null;
 return <section className="panel"><h3>Документы процесса</h3>
 <p className="muted">После согласования и закрытия задачи в Kaneo результат публикуется в GitHub.</p>
 {[...groups].map(([type,views])=>{
  views.sort((a,b)=>b.revision.version-a.revision.version);
  const view=views.find(v=>v.revision.id===selected[type])??views[0],r=view.revision;
  const raw=detail.work.find(w=>w.taskId===r.sourceTaskId&&w.state==="COMPLETE")?.result.artifact;
  const title=artifactNames[type]??type;
  return <article className="runtime-work" key={type}>
   <strong>{title}</strong>
   <select aria-label={"Редакция · "+title} value={r.id} onChange={e=>select({...selected,[type]:e.target.value})}>
    {views.map(v=><option key={v.revision.id} value={v.revision.id}>Редакция {v.revision.version} · {artifactStates[v.status]??v.status}</option>)}
   </select>
   {typeof raw==="string"?<><details key={r.id}><summary>Открыть документ</summary><ArtifactDocument raw={raw} heading={title} status={artifactStates[view.status]}/></details>
    <button onClick={()=>download(raw,type+"-v"+r.version+".json")}>Скачать JSON</button></>:<p>Нет текста этой редакции.</p>}
   <GitDocument key={r.id} view={view} id={detail.instance.id} connection={connection} editable={editable&&!!detail.passport&&detail.instance.state!=="CANCELLED"}/>
  </article>;
 })}
 </section>;
}
