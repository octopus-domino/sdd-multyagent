import {jsonLayout} from "./json-layout";
import {ValidationFailures,revisionReceipt} from "./ValidationFailures";
import {parseArtifact} from "./artifact-document";
import {Revision} from "./GraphReader";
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
 const url=receipt&&typeof receipt==="object"&&"url" in receipt&&typeof receipt.url==="string"&&
    "sha256" in receipt&&receipt.sha256===r.sha256?receipt.url:"";
 const prefix=/^https:\/\/github\.com\/[\w.-]+\/[\w.-]+\/blob\/[a-f0-9]{40}\//.exec(url)?.[0];
 const path=prefix?url.slice(prefix.length):"";
 const relative=path.slice(("openspec/changes/calc-"+id+"/").length);
 if(path.startsWith("openspec/changes/calc-"+id+"/")&&
   (/^specs\/[a-z][a-z0-9-]*\/spec\.md$/.test(relative)||["tasks.md","design.md","evidence/"+r.type+".md"].includes(relative)))
  return <a target="_blank" rel="noreferrer" href={url}>Открыть в OpenSpec ↗</a>;
 const legacy=path==="docs/"+r.type+"/"+r.sha256+"/README.md"?<a target="_blank" rel="noreferrer" href={url}>Исходная публикация ↗</a>:null;
 if(view.status!=="PUBLISHED")return legacy;
 if(!editable)return legacy??<small>Публикацию в GitHub может проверить оператор.</small>;
 async function publish(){
  setError("");setBusy(true);
  try{setSaved(await publishDocument(connection,id,r.id));}
  catch(e){setError(errorText(e));}finally{setBusy(false);}
 }
 return <>{legacy}<button disabled={busy} onClick={publish}>{busy?"Проверяем GitHub…":"Найти или опубликовать в OpenSpec"}</button>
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
 const repo=detail.project?.snapshot.settings.github.repository;
 const branch="sdd-docs/"+detail.instance.id;
 return <section className="panel"><h3>Документы процесса</h3>
 {repo&&/^[\w.-]+\/[\w.-]+$/.test(repo)&&detail.artifacts.some(a=>a.status==="PUBLISHED")&&
  <a target="_blank" rel="noreferrer" href={"https://github.com/"+repo+"/tree/"+branch+"/openspec/changes/calc-"+detail.instance.id}>Открыть изменение OpenSpec в GitHub ↗</a>}
 <p className="muted">После согласования этапа результат добавляется в OpenSpec. Связанные работы закрываются в Kaneo. Для кода требуется подтверждённый PR.</p>
 {[...groups].map(([type,views])=>{
  views.sort((a,b)=>b.revision.version-a.revision.version);
  const view=views.find(v=>v.revision.id===selected[type])??views[0],r=view.revision;
  const raw=detail.work.find(w=>w.taskId===r.sourceTaskId&&w.state==="COMPLETE")?.result.artifact;
  const api=type==="api"&&typeof raw==="string"?parseArtifact(raw)?.files["openapi.json"]:undefined;
  const title=artifactNames[type]??type;
  return <article className="runtime-work" key={type}>
   <strong>{title}</strong>
   <select aria-label={"Редакция · "+title} value={r.id} onChange={e=>select({...selected,[type]:e.target.value})}>
    {views.map(v=><option key={v.revision.id} value={v.revision.id}>Редакция {v.revision.version} · {artifactStates[v.status]??v.status}</option>)}
   </select>
   <ValidationFailures receipt={revisionReceipt(view)} raw={typeof raw==="string"?raw:undefined}/>
   {typeof raw==="string"?<><details key={r.id}><summary>Открыть документ</summary><Revision.Provider value={r.id}><ArtifactDocument raw={raw} heading={title} status={artifactStates[view.status]}/></Revision.Provider></details>
    {api&&<button onClick={()=>download(jsonLayout(api),"openapi.json")}>Скачать openapi.json</button>}
    <button onClick={()=>download(raw,type+"-v"+r.version+".json")}>{api?"Скачать всю редакцию JSON":"Скачать JSON"}</button></>:<p>Нет текста этой редакции.</p>}
   <GitDocument key={r.id} view={view} id={detail.instance.id} connection={connection} editable={editable&&!!detail.passport&&detail.instance.state!=="CANCELLED"}/>
  </article>;
 })}
 </section>;
}
