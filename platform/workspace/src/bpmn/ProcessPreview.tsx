import {useEffect,useRef,useState} from "react";
import {createPortal} from "react-dom";
import Viewer from "bpmn-js/lib/NavigatedViewer";
import moddle from "./sdd-moddle.json";
import {errorText} from "../api";
import {getRevision,type AuthoringConnection,type ServerDraft} from "./authoring-api";
import {forkPublication,publicationSources,type Publication} from "./runtime-api";
import {packageIds,templateById} from "./template-library";
import {RoleDiagram} from "./RoleDiagram";
import Designer,{type Draft,diagramData,colorRoles,DiagramModes} from "./ProcessDesigner";
import "./process-preview.css";


export type PreviewSource={publication:Publication}|{template:string}|{draft:Draft;group:Draft[]};
type Canvas={zoom:(factor?:number|"fit-viewport")=>number;scrollToElement:(id:string)=>void};
function Diagram({xml,openChild}:{xml:string;openChild:(id:string)=>void}){
 const host=useRef<HTMLDivElement>(null),canvas=useRef<Canvas|null>(null);
 const [view,setView]=useState<"lanes"|"diagram"|"native">("diagram");
 const [data,setData]=useState<ReturnType<typeof diagramData>>();
 const [selected,select]=useState<string|null>(null);
 const [failed,setFailed]=useState(false);
 useEffect(()=>{
  let active=true;
  const viewer=new Viewer({container:host.current!,moddleExtensions:{sdd:moddle}});
  viewer.on("element.click",({element}:{element:{businessObject?:{calledElement?:string}}})=>{
   const child=element.businessObject?.calledElement;if(child)openChild(child);
  });
  void viewer.importXML(xml).then(()=>{
   if(!active)return;
   colorRoles(viewer);
   const graph=diagramData(viewer);
   if(graph.nodes.length)setData(graph);else setView("native");
   const c=viewer.get<Canvas>("canvas");canvas.current=c;
   c.zoom("fit-viewport");
   if(c.zoom()<0.65){
    c.zoom(0.85);
    const start=viewer.get<{filter:(fn:(e:{type:string})=>boolean)=>{id:string}[]}>("elementRegistry").filter(e=>e.type==="bpmn:StartEvent")[0];
    if(start)c.scrollToElement(start.id);
   }
  }).catch(()=>{if(active)setFailed(true);});
  return ()=>{active=false;canvas.current=null;viewer.destroy();};
 },[xml]);
 function zoom(scale:number){
  const c=canvas.current;if(c)c.zoom(Math.max(.05,Math.min(3,c.zoom()*scale)));
 }
 return <>
  <div className="bpmn-view-tabs"><DiagramModes view={view} change={setView}/></div>
  <div className="bpmn-diagram-legend"><span><i className="legend-agent"/> Цифровой двойник</span><span><i className="legend-human"/> Человек</span><span><i className="legend-service"/> Автоматически</span><span><i className="legend-stage"/> Подпроцесс</span></div>
  {data&&view!=="native"&&<RoleDiagram key={view} {...data} withLanes={view==="lanes"} selected={selected} readOnly
    onSelect={id=>{select(id);const child=data.nodes.find(n=>n.id===id)?.child;if(child)openChild(child);}}
    onOpenChild={openChild} onNative={()=>setView("native")}/>}
  <div className="process-map" style={{visibility:data&&view!=="native"?"hidden":"visible"}}>
  <div className="process-canvas" ref={host}/>
  {failed&&<p role="alert" className="notice error">Не удалось отобразить BPMN этой редакции.</p>}
  <div className="process-zoom"><button onClick={()=>zoom(.8)} aria-label="Уменьшить">−</button>
   <button onClick={()=>canvas.current?.zoom("fit-viewport")}>Вписать</button>
   <button onClick={()=>zoom(1.25)} aria-label="Увеличить">+</button></div>
 </div></>;
}

export default function ProcessPreview({connection,source,onClose}:{connection?:AuthoringConnection;source:PreviewSource;onClose:(copied:boolean)=>void}){
 const modal=useRef<HTMLDialogElement>(null);
 const publication="publication" in source?source.publication:null;
 const root=publication?.draftId??("template" in source?source.template:"draft" in source?source.draft.groupId??source.draft.id:"");
 const [selected,select]=useState("draft" in source?source.draft.id:root);
 const [rows,setRows]=useState<Draft[]>(()=>{
  if("draft" in source)return source.group;
  if("template" in source)return packageIds(source.template).map(id=>{
   const t=templateById(id);return {id,name:t.name,xml:t.xml,templateId:t.id,templateRevision:t.revision,updatedAt:""};
  });
  return [];
 });
 const [error,setError]=useState(""),[busy,setBusy]=useState(false),[copy,setCopy]=useState<ServerDraft|null>(null);
 const [requestId]=useState(()=>crypto.randomUUID());
 const current=rows.find(d=>d.id===selected);
 useEffect(()=>{const dialog=modal.current!;dialog.showModal();return ()=>dialog.close();},[]);
 useEffect(()=>{
  if(!connection||!publication)return;
  let alive=true;
  void publicationSources(connection,publication.id).then(items=>{if(alive)setRows(items);}).catch(e=>{if(alive)setError(errorText(e));});
  return ()=>{alive=false;};
 },[connection?.team.id,connection?.token,publication?.id]);
 useEffect(()=>{
  if(!connection||!current||current.xml||current.version===undefined||publication)return;
  let alive=true;setError("");
  void getRevision(connection,current.id,current.version).then(row=>{if(alive)setRows(old=>old.map(d=>d.id===row.id?row:d));})
    .catch(e=>{if(alive)setError(errorText(e));});
  return ()=>{alive=false;};
 },[current,connection?.team.id,connection?.token]);
 function close(){
  if(!busy&&(!copy||window.confirm("Закрыть редактор? Убедитесь, что сохранили правки в копии.")))onClose(!!copy);
 }
 async function fork(){
  if(!connection?.team.editable||!publication||busy)return;
  setBusy(true);setError("");
  try{setCopy(await forkPublication(connection,publication.id,requestId));}
  catch(e){setError(errorText(e));}finally{setBusy(false);}
 }
 return createPortal(<dialog className="process-preview" ref={modal} aria-label="Схема BPMN" onCancel={e=>{e.preventDefault();close();}}>
  <header><div><strong>{copy?"Редактирование копии":publication?"Опубликованная схема BPMN":"Просмотр BPMN"}</strong>
   <p>{publication?new Date(publication.createdAt).toLocaleString("ru-RU")+" · Публикация "+publication.id.slice(0,8)+" · Изменения копии не затронут действующий запуск.":"Только просмотр"}</p></div>
   {publication&&connection?.team.editable&&!copy&&<button className="primary" disabled={!current||busy} onClick={()=>void fork()}>{busy?"Создаём копию…":"Создать копию для правки"}</button>}
   <button disabled={busy} onClick={close}>Закрыть</button></header>
  {error&&<p role="alert" className="notice error">{error}</p>}
  {copy&&connection?<div className="process-copy">
    <Designer preview={false} server={connection} initialTarget={{draftId:copy.id,activityId:"",version:copy.version}}/>
   </div>:current?<><div className="process-picker">
    <label>Схема<select value={selected} onChange={e=>select(e.target.value)}>
     {rows.map(d=><option key={d.id} value={d.id}>{d.id===root?"Основная · ":""}{d.name}{d.version!==undefined?" · ред. "+d.version:""}</option>)}
    </select></label>
    {selected!==root&&rows.some(d=>d.id===root)&&<button onClick={()=>select(root)}>К основной схеме</button>}
   </div>
   {current.xml&&<Diagram key={selected} xml={current.xml} openChild={id=>{const child=rows.find(d=>d.templateId===id);if(child)select(child.id);}}/>}
  </>:!error&&<p>Загружаем схему…</p>}
 </dialog>,document.body);
}
