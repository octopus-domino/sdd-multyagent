import {revision as methodRevision} from "./delivery";
import {EngineeringCenter} from "./EngineeringCenter";
import {expand} from "./dmn";
import {artifactNames} from "./RuntimeRoute";
import {StorySettings} from "./StoryContextPanel";
import {useEffect,useRef,useState,type ChangeEvent,type MouseEvent as ReactMouseEvent,type DragEvent as ReactDragEvent} from "react";
import Modeler from "bpmn-js/lib/Modeler";
import "bpmn-js/dist/assets/diagram-js.css";
import "bpmn-js/dist/assets/bpmn-js.css";
import "bpmn-js/dist/assets/bpmn-font/css/bpmn.css";
import moddle from "./sdd-moddle.json";
import {templates,templateNames,templateById,packageIds,type Template} from "./template-library";
import {TemplateLibrary} from "./TemplateLibrary";
import {BusinessRoute} from "./BusinessRoute";
import {RoleDiagram} from "./RoleDiagram";
import {visualKind,roleVisual,kindColors,kindLabels,roleVisuals} from "./role-visuals";
import {PublicationPanel} from "./PublicationPanel";
import RuntimePanel from "./RuntimePanel";
import type {EditTarget} from "./ApprovalProjection";
import {errorText,ApiFailure} from "../api";
import {listDrafts,getDraft,cloneDraft,saveServerDraft,listRevisions,getRevision,archivePackage,type AuthoringConnection,type Revision} from "./authoring-api";
import type {RouteNode,RouteEdge} from "./business-route";
import {routeOrthogonal,labelPosition,segmentHits,type Point,type Obstacle} from "./edge-router.mjs";
import {catalog,roles,supportedRoles,getOperation,readMappings,readCondition,taskIssues,operationForKind,type Kind,type Mapping,type Condition} from "./catalog";
import {attributeKeys,defaults,checkXmlText,filename,storageKey,nonExecutableXml,type TaskAttributes} from "./editor-utils";
import "./designer.css";

// Narrow interfaces at the modeler boundary; runtime behavior is provided by bpmn-js.
type BO={get(key:string):unknown;set(key:string,value:unknown):void;$type:string;name?:string;default?:BO;id:string};
type Element={id:string;type:string;businessObject:BO;x?:number;y?:number;width?:number;height?:number;source?:Element;target?:Element;parent?:Element;incoming?:Element[];outgoing?:Element[];labelTarget?:Element;label?:Element;children?:Element[];waypoints?:Point[];hidden?:boolean};
type Canvas={zoom(value?:number|"fit-viewport"):number;resized():void;scrollToElement(e:Element):void;getRootElement():Element;addMarker(e:Element,marker:string):void;removeMarker(e:Element,marker:string):void};
type Modeling={updateProperties(e:Element,props:Record<string,unknown>):void;removeElements(e:Element[]):void;reconnectEnd(e:Element,target:Element,docking:{x:number;y:number}):void;updateWaypoints(e:Element,points:Point[],hints?:Record<string,unknown>):void;moveShape(e:Element,delta:Point,parent?:Element):void};
type Factory={createShape(props:Record<string,unknown>):Element;createParticipantShape():Element};
type Services={canvas:Canvas;modeling:Modeling;elementFactory:Factory;create:{start(event:Event,shape:Element):void};autoPlace:{append(source:Element,shape:Element):Element};selection:{select(element:Element|null):void;get():Element[]};elementRegistry:{get(id:string):Element|undefined;getAll():Element[];getGraphics(e:Element|string):SVGElement|undefined};commandStack:{undo():void;redo():void;canUndo():boolean;canRedo():boolean;registerHandler(command:string,handler:new()=>object):void;execute(command:string,context:unknown):void};bpmnReplace:{replaceElement(e:Element,target:{type:string}):Element};globalConnect:{start(event:Event):void};rules:{allowed(action:string,context:Record<string,unknown>):unknown}};
const service=<K extends keyof Services>(modeler:Pick<Modeler,"get">,key:K)=>modeler.get(key) as Services[K];
const text=(bo:BO,key:string)=>String(bo.get(key)??"");
function outputReferences(e:Element):string[]{try{const raw=text(e.businessObject,"sdd:outputMappings");if(raw){const rows=JSON.parse(raw);if(Array.isArray(rows))return rows.map(x=>String(x.target??"")).filter(Boolean);}}catch{/* malformed input is shown in properties */}return (getOperation(text(e.businessObject,"sdd:operationKey"))?.outputs??[]).map(port=>e.id+"."+port);}
const isTask=(e:Element)=>/Task$/.test(e.type);
const kindOf=(e:Element):Kind=>{const s=text(e.businessObject,"sdd:executorKind");return e.type==="bpmn:UserTask"||e.type==="bpmn:ManualTask"?"HUMAN":s==="AGENT"?"AGENT":s==="HUMAN"?"HUMAN":"SERVICE";};

type RouteChange={edge:Element;points:Point[];label?:Element;labelAt?:Point};
type RouteBatch={changes:RouteChange[]};
const roleMarkers=["sdd-role-agent","sdd-role-human","sdd-role-service","sdd-role-stage"] as const;
const containers=new Set(["bpmn:Lane","bpmn:Participant","bpmn:Group","bpmn:Process","bpmn:Collaboration"]);
function visibleElements(m:Pick<Modeler,"get">):Element[]{
 const root=service(m,"canvas").getRootElement();
 return service(m,"elementRegistry").getAll().filter(e=>{
  if(e.hidden||e===root)return false;
  let p=e.parent;const seen=new Set<Element>();
  while(p&&!seen.has(p)){if(p.hidden)return false;if(p===root)return true;seen.add(p);p=p.parent;}
  return false;
 });
}
function rectOf(e:Element):Obstacle|null{
 const {x,y,width,height}=e;
 if(x===undefined||y===undefined||width===undefined||height===undefined||![x,y,width,height].every(Number.isFinite)||width<=0||height<=0)return null;
 return {id:e.id,x,y,width,height,round:/Event$|Gateway$/.test(e.type)};
}
function routingGeometry(m:Modeler){
 const all=visibleElements(m);
 const edges=all.filter(e=>e.source&&e.target&&e.waypoints&&["bpmn:SequenceFlow","bpmn:MessageFlow","bpmn:Association","bpmn:DataInputAssociation","bpmn:DataOutputAssociation"].includes(e.type));
 const obstacles=all.filter(e=>!e.waypoints&&!containers.has(e.type)&&!(e.labelTarget?.waypoints)&&
  !(e.type==="bpmn:SubProcess"&&e.children?.some(child=>!child.labelTarget&&!child.waypoints)))
  .map(rectOf).filter((r):r is Obstacle=>r!==null);
 return {edges,obstacles};
}
function registerRouting(m:Modeler){
 const modeling=service(m,"modeling");
 // A single command groups all the native geometry edits: undo/redo stays on the bpmn-js command stack.
 class RoutingBatchHandler{
  static $inject:string[]=[];
  preExecute(ctx:RouteBatch){
   for(const c of ctx.changes){
    modeling.updateWaypoints(c.edge,c.points,{labelBehavior:false});
    if(c.label&&c.labelAt&&c.label.x!==undefined&&c.label.y!==undefined){
     modeling.moveShape(c.label,{x:c.labelAt.x-c.label.x,y:c.labelAt.y-c.label.y},c.label.parent);
    }
   }
  }
  execute(){return [];}
  revert(){return [];}
 }
 service(m,"commandStack").registerHandler("sdd.routeArrows",RoutingBatchHandler);
}
export function DiagramModes({view,change,edit=false}:{view:string;change:(mode:"diagram"|"lanes"|"native")=>void;edit?:boolean}){
 return <>{(["diagram","lanes","native"] as const).map(mode=><button key={mode} type="button" className={view===mode?"active":""} aria-pressed={view===mode} onClick={()=>change(mode)}>
  {mode==="lanes"?"С дорожками":mode==="diagram"?"Упрощённая схема":edit?"Редактировать на холсте":"Исходная схема"}
 </button>)}</>;
}
export function diagramData(m:Pick<Modeler,"get">){
 return diagramElements(visibleElements(m).filter(e=>!e.labelTarget));
}
function diagramElements(elements:Element[]){
 const projectionNodes:RouteNode[]=elements.filter(e=>!e.waypoints&&!containers.has(e.type)&&/Task$|Event$|Gateway$|SubProcess$|CallActivity$|DataObjectReference$|DataStoreReference$|TextAnnotation$/.test(e.type))
  .map(e=>({id:e.id,type:e.type,name:e.businessObject.name??"",kind:isTask(e)?kindOf(e):"",role:text(e.businessObject,"sdd:roleKey"),operation:text(e.businessObject,"sdd:operationKey"),output:text(e.businessObject,"sdd:outputName"),child:e.type==="bpmn:CallActivity"?text(e.businessObject,"calledElement"):undefined}));
 const projectionEdges:RouteEdge[]=elements.filter(e=>e.source&&e.target&&e.waypoints).map(e=>({id:e.id,from:e.source!.id,to:e.target!.id,type:e.type,name:e.businessObject.name??"",condition:text(e.businessObject,"sdd:condition"),isDefault:e.source?.businessObject.default?.id===e.id}));
 return {nodes:projectionNodes,edges:projectionEdges};
}
export function colorRoles(m:Pick<Modeler,"get">){
 const canvas=service(m,"canvas"),registry=service(m,"elementRegistry");
 const svg="http://www.w3.org/2000/svg";
 // Color every rendered task, including inactive root planes. The editor may be
 // temporarily hidden while the library or projected lane view is displayed.
 for(const e of registry.getAll()){
  if(e.labelTarget||(!isTask(e)&&e.type!=="bpmn:CallActivity"&&e.type!=="bpmn:SubProcess"))continue;
  const kind=visualKind(e.type,isTask(e)?kindOf(e):"");
  for(const marker of roleMarkers)canvas.removeMarker(e,marker);
  canvas.addMarker(e,kind==="STAGE"?"sdd-role-stage":kind==="AGENT"?"sdd-role-agent":kind==="HUMAN"?"sdd-role-human":"sdd-role-service");
  const graphic=registry.getGraphics(e.id);
  const visual=graphic?.matches(".djs-visual")?graphic:graphic?.querySelector(".djs-visual");
  if(!visual)continue;
  // bpmn-js writes presentation styles directly on SVG rectangles. Styling only
  // a CSS marker on the outer group can lose to those inline styles.
  const body=Array.from(visual.children).find(child=>child.localName==="rect") as SVGRectElement|undefined;
  if(body){
   const palette=kindColors[kind];
   body.style.setProperty("fill",palette.fill,"important");
   body.style.setProperty("stroke",palette.stroke,"important");
   body.style.setProperty("fill-opacity","1","important");
  }
  visual.querySelectorAll(".sdd-role-glyph").forEach(g=>g.remove());
  if(kind==="STAGE"||!e.width||e.width<75)continue;
  const role=roleVisual(kind,text(e.businessObject,"sdd:roleKey"),text(e.businessObject,"sdd:operationKey"));
  const g=document.createElementNS(svg,"g");g.setAttribute("class","sdd-role-glyph");
  g.setAttribute("transform","translate("+(e.width-23)+" 5) scale(.67)");
  g.setAttribute("fill","none");g.setAttribute("stroke",kindColors[kind].ink);g.setAttribute("stroke-width","1.9");
  g.setAttribute("stroke-linecap","round");g.setAttribute("stroke-linejoin","round");g.setAttribute("pointer-events","none");
  const path=document.createElementNS(svg,"path");path.setAttribute("d",role.path);g.appendChild(path);
  const title=document.createElementNS(svg,"title");title.textContent=kindLabels[kind]+" · "+role.label;g.appendChild(title);
  visual.appendChild(g);
  if(e.width>=125&&role.short){
   const label=document.createElementNS(svg,"text");label.setAttribute("class","sdd-role-glyph");label.setAttribute("x",String(e.width-29));
   label.setAttribute("y","16");label.setAttribute("font-size","9");label.setAttribute("font-weight","650");label.setAttribute("text-anchor","end");
   label.setAttribute("fill",kindColors[kind].ink);label.setAttribute("pointer-events","none");label.textContent=role.short;visual.appendChild(label);
  }
 }
}

type Block={label:string;type:string;kind?:Kind;icon:string;eventDefinitionType?:string};
const blocks:Block[]=[
 {label:"Начало",type:"bpmn:StartEvent",icon:"○"},
 {label:"Человек",type:"bpmn:UserTask",kind:"HUMAN",icon:"♙"},
 {label:"Цифровой двойник",type:"bpmn:ServiceTask",kind:"AGENT",icon:"◇"},
 {label:"Операция",type:"bpmn:ServiceTask",kind:"SERVICE",icon:"⚙"},
 {label:"Решение",type:"bpmn:ExclusiveGateway",icon:"◇"},
 {label:"Параллельно",type:"bpmn:ParallelGateway",icon:"⊕"},
 {label:"Ожидание",type:"bpmn:IntermediateCatchEvent",icon:"◎"},
 {label:"Подпроцесс",type:"bpmn:SubProcess",icon:"⊞"},
 {label:"Вызов процесса",type:"bpmn:CallActivity",icon:"▣"},
 {label:"Документ",type:"bpmn:DataObjectReference",icon:"▤"},
 {label:"Конец",type:"bpmn:EndEvent",icon:"●"}
];
const extraBlocks:Block[]=[
 {label:"Пул",type:"bpmn:Participant",icon:"▥"},
 {label:"Включающая развилка",type:"bpmn:InclusiveGateway",icon:"◇"},
 {label:"Развилка по событиям",type:"bpmn:EventBasedGateway",icon:"◇"},
 {label:"Таймер",type:"bpmn:IntermediateCatchEvent",eventDefinitionType:"bpmn:TimerEventDefinition",icon:"◷"},
 {label:"Получить сообщение",type:"bpmn:IntermediateCatchEvent",eventDefinitionType:"bpmn:MessageEventDefinition",icon:"✉"},
 {label:"Отправить сообщение",type:"bpmn:IntermediateThrowEvent",eventDefinitionType:"bpmn:MessageEventDefinition",icon:"✉"},
 {label:"Ручная задача",type:"bpmn:ManualTask",icon:"♙"},
 {label:"Бизнес-правило",type:"bpmn:BusinessRuleTask",icon:"▤"},
 {label:"Хранилище данных",type:"bpmn:DataStoreReference",icon:"▥"},
 {label:"Аннотация",type:"bpmn:TextAnnotation",icon:"▤"}
];
export type Draft={id:string;name:string;xml:string;templateId:string|null;updatedAt:string;groupId?:string;templateRevision?:number;version?:number;sha256?:string;};
type DraftHeader=Omit<Draft,"xml"|"updatedAt">;
type Issue={id:string;message:string};
const emptyId=()=>crypto.randomUUID();
function message(error:unknown){return error instanceof Error?error.message:"Не удалось выполнить действие.";}
function exportFile(xml:string,name:string){const url=URL.createObjectURL(new Blob([xml],{type:"application/xml;charset=utf-8"}));const a=document.createElement("a");a.href=url;a.download=filename(name);a.click();setTimeout(()=>URL.revokeObjectURL(url),2000);}
function translate(str:string,replacements?:Record<string,string>){const dictionary:Record<string,string>={"Create start event":"Начальное событие","Create end event":"Конечное событие","Create gateway":"Развилка","Create task":"Задание","Create expanded sub-process":"Подпроцесс","Create pool/participant":"Пул / участник","Create data object reference":"Объект данных","Activate hand tool":"Перемещение холста","Activate lasso tool":"Выделение","Activate create/remove space tool":"Раздвинуть элементы","Activate global connect tool":"Соединить элементы","Append task":"Добавить задание","Append end event":"Добавить конец","Append gateway":"Добавить развилку","Remove":"Удалить","Change element":"Изменить тип","Connect using sequence/message flow or association":"Соединить"};return (dictionary[str]??str).replace(/\{([^}]+)\}/g,(_,key:string)=>replacements?.[key]??"{"+key+"}");}
function readLocal():Draft[]{try{const v:unknown=JSON.parse(localStorage.getItem(storageKey("index"))??"[]");return Array.isArray(v)?v.filter(x=>x&&typeof x.id==="string"&&typeof x.name==="string"&&typeof x.xml==="string"&&typeof x.updatedAt==="string").slice(0,80):[];}catch{return [];}}
export default function ProcessDesigner({preview=true,server,onChangeTeam,initialTarget,onApprovals,canManageSkills}:{canManageSkills?:boolean;preview?:boolean;server?:AuthoringConnection;onChangeTeam?:()=>void;initialTarget?:EditTarget;onApprovals?:()=>void}){
 const host=useRef<HTMLDivElement>(null),file=useRef<HTMLInputElement>(null),model=useRef<Modeler|null>(null);
 const [selected,setSelected]=useState<Element|null>(null),[tick,refresh]=useState(0),[ready,setReady]=useState(false),[busy,setBusy]=useState(false);
 const [error,setError]=useState(""),[notice,setNotice]=useState(""),[issues,setIssues]=useState<Issue[]>([]),[advanced,setAdvanced]=useState(false);
 const [draft,setDraft]=useState<DraftHeader>({id:emptyId(),name:"Новый процесс",templateId:null});
 const [saved,setSaved]=useState<Draft[]>(()=>server?[]:readLocal()),[library,setLibrary]=useState(true),[trail,setTrail]=useState<string[]>([]),[properties,setProperties]=useState(true),[wide,setWide]=useState(false);
 const [libraryBusy,setLibraryBusy]=useState(false);
 const initialOpened=useRef(false);
 const [guardSettings,setGuardSettings]=useState(false);
 const [runtimeOpen,setRuntimeOpen]=useState(false),[publicationOpen,setPublicationOpen]=useState(false);
 const [directoryLoading,setDirectoryLoading]=useState(!!server),[conflict,setConflict]=useState(false),[history,setHistory]=useState<Revision[]|null>(null);
 const savedRef=useRef(saved);savedRef.current=saved;
 const saving=useRef<Promise<boolean>|null>(null);
 const cloneRequest=useRef<{template:string;revision:number;id:string}|null>(null);
 const connection=useRef(server);connection.current=server;
 useEffect(()=>{if(!server)return;let alive=true;setDirectoryLoading(true);void listDrafts(server).then(rows=>{if(alive){savedRef.current=rows;setSaved(rows);}}).catch(e=>{if(alive)setError(errorText(e));}).finally(()=>{if(alive)setDirectoryLoading(false);});return()=>{alive=false;};},[server?.token,server?.team.id]);
 const [view,setView]=useState<"route"|"diagram"|"lanes"|"native">("diagram"),[technical,setTechnical]=useState(false);
 const [dirty,setDirty]=useState(false);
 useEffect(()=>{setTechnical(false);},[selected?.id]);
 const dirtyRef=useRef(false),importing=useRef(false),saveTimer=useRef<ReturnType<typeof setTimeout>|null>(null),alive=useRef(true),generation=useRef(0),savedGeneration=useRef(-1);
 const current=useRef(draft);current.current=draft;
 const openChildRef=useRef<(key:string)=>void>(()=>{});
 const updateDirty=(v:boolean)=>{if(v)generation.current++;dirtyRef.current=v;setDirty(v);};
 async function xmlOf(m:Modeler){const result=await m.saveXML({format:true});if(!result.xml)throw Error("Схема не сохранена.");return nonExecutableXml(result.xml);}
 function persistMany(rows:Draft[]){if(connection.current)throw Error("Server storage required");const keys=new Set(rows.map(x=>x.id));const list=readLocal().filter(x=>!keys.has(x.id));const next=[...rows,...list];if(next.length>80)throw Error("Лимит 80 учебных черновиков. Экспортируйте и удалите лишние.");localStorage.setItem(storageKey("index"),JSON.stringify(next));savedRef.current=next;setSaved(next);}
 function persist(row:Draft){persistMany([row]);}
 async function saveOnce():Promise<boolean>{
  const m=model.current;if(!m||importing.current||conflict)return false;if(!dirtyRef.current)return true;
  const d={...current.current},revision=generation.current,conn=connection.current;
  try{
   const xml=await xmlOf(m);if(!alive.current||current.current.id!==d.id||importing.current||revision<savedGeneration.current)return false;
   if(conn){
    const row=await saveServerDraft(conn,d.id,d.name,xml,d.version??-1);
    if(!alive.current||current.current.id!==d.id)return false;
    const updated={...current.current,groupId:row.groupId,version:row.version,sha256:row.sha256};
    current.current=updated;setDraft(updated);
    const next=[row,...savedRef.current.filter(x=>x.id!==row.id)];savedRef.current=next;setSaved(next);
   }else persist({...d,xml,updatedAt:new Date().toISOString()});
   savedGeneration.current=revision;if(generation.current===revision)updateDirty(false);
   setNotice(conn?"Редакция сохранена на сервере.":"Черновик сохранён в этом браузере.");return !dirtyRef.current;
  }catch(e){if(alive.current){if(e instanceof ApiFailure&&e.status===409)setConflict(true);setError(conn?errorText(e):message(e));}return false;}
 }
 async function saveDraft():Promise<boolean>{
  if(saving.current){await saving.current;if(!dirtyRef.current)return true;return false;}
  const pending=saveOnce();saving.current=pending;try{return await pending;}finally{if(saving.current===pending)saving.current=null;}
 }
 const saveRef=useRef(saveDraft);saveRef.current=saveDraft;
 function schedule(){if(saveTimer.current)clearTimeout(saveTimer.current);if(connection.current)return;saveTimer.current=setTimeout(()=>void saveRef.current(),850);}
 useEffect(()=>{
  if(!host.current)return;alive.current=true;
  const m=new Modeler({container:host.current,moddleExtensions:{sdd:moddle},additionalModules:[{translate:["value",translate]}]});
  registerRouting(m);
  model.current=m;importing.current=true;
  // Observe each native shape render BEFORE the default renderer handles it.
  // Paint on the next frame, after its SVG exists. Never intercept render output,
  // edit DI, or add a modeling command merely to show role colors.
  let paintFrame=0;
  const queuePaint=()=>{
   if(paintFrame)return;
   paintFrame=requestAnimationFrame(()=>{paintFrame=0;if(alive.current&&model.current===m)colorRoles(m);});
  };
  m.on("render.shape",2000,queuePaint);
  m.on("import.done",queuePaint);
  m.on("root.set",queuePaint);
  m.on("selection.changed",(event:unknown)=>{const a=(event as {newSelection?:Element[]}).newSelection??[];setSelected(a.length===1?(a[0].labelTarget??a[0]):null);});
  m.on("element.dblclick",1800,(event:unknown)=>{const e=(event as {element?:Element}).element;if(e?.type==="bpmn:CallActivity"){service(m,"selection").select(e);openChildRef.current(text(e.businessObject,"calledElement"));return false;}});
  m.on("commandStack.changed",()=>{refresh(x=>x+1);queuePaint();if(!importing.current){updateDirty(true);setIssues([]);schedule();}});
  void m.createDiagram().then(()=>{if(!alive.current)return;colorRoles(m);setReady(true);}).catch(e=>{if(alive.current)setError(message(e));}).finally(()=>{importing.current=false;});
  const ro=new ResizeObserver(()=>{if(alive.current&&host.current?.offsetWidth){service(m,"canvas").resized();queuePaint();}});ro.observe(host.current);
  const unload=(event:BeforeUnloadEvent)=>{if(dirtyRef.current){event.preventDefault();event.returnValue="";}};
  window.addEventListener("beforeunload",unload);
  return()=>{alive.current=false;if(paintFrame)cancelAnimationFrame(paintFrame);ro.disconnect();window.removeEventListener("beforeunload",unload);if(saveTimer.current)clearTimeout(saveTimer.current);m.destroy();model.current=null;};
 },[]);
 async function open(xml:string|undefined,next:DraftHeader,persisted=false){
  const m=model.current;if(!m||busy)return false;
  if(dirtyRef.current){await saveDraft();if(dirtyRef.current){setError("Не удалось сохранить текущую схему. Открытие отменено.");return false;}}
  if(saveTimer.current)clearTimeout(saveTimer.current);
  setBusy(true);setError("");setNotice("");setIssues([]);importing.current=true;
  let previous:string|undefined;
  try {
   if(xml)checkXmlText(xml);previous=await xmlOf(m);
   if(xml)await m.importXML(nonExecutableXml(xml));else await m.createDiagram();
   current.current=next;savedGeneration.current=-1;setDraft(next);setSelected(null);setReady(true);setLibrary(false);setView("diagram");setTechnical(false);setConflict(false);setHistory(null);setPublicationOpen(false);updateDirty(!persisted);
   requestAnimationFrame(()=>{if(alive.current&&model.current===m){service(m,"canvas").resized();colorRoles(m);readableFit(m);}});
   return true;
  }catch(e){setError(message(e));if(previous)try{await m.importXML(previous);service(m,"canvas").zoom("fit-viewport");}catch{setReady(false);}return false;}
  finally{importing.current=false;setBusy(false);if(dirtyRef.current)schedule();}
 }
 function goToStart(m:Modeler){const start=visibleElements(m).find(e=>e.type==="bpmn:StartEvent");if(start)service(m,"canvas").scrollToElement(start);}
 function readableFit(m:Modeler){const canvas=service(m,"canvas");canvas.zoom("fit-viewport");if(canvas.zoom()<.8){canvas.zoom(.8);goToStart(m);}}
 function readableZoom(m:Modeler){service(m,"canvas").zoom(1);goToStart(m);}
 function rerouteArrows(){execute(m=>{
  const {edges,obstacles}=routingGeometry(m);
  if(!edges.length){setNotice("На схеме пока нет соединений.");return;}
  const ids=new Set(obstacles.map(o=>o.id));
  const possible=edges.filter(e=>ids.has(e.source!.id)&&ids.has(e.target!.id));
  const specs=possible.map(e=>({id:e.id,source:e.source!.id,target:e.target!.id}));
  let result=routeOrthogonal(obstacles,specs,12);
  if(result.failed.length){const tighter=routeOrthogonal(obstacles,specs,5);if(tighter.failed.length<result.failed.length)result=tighter;}
  if(result.failed.length){const tighter=routeOrthogonal(obstacles,specs,1);if(tighter.failed.length<result.failed.length)result=tighter;}
  const routes=result.routes;
  const allPaths=edges.map(e=>Object.hasOwn(routes,e.id)?routes[e.id]:e.waypoints??[]);
  const labels=[...obstacles];const changes:RouteChange[]=[];
  for(const edge of possible){
   if(!Object.hasOwn(routes,edge.id))continue;
   const points=routes[edge.id];const l=edge.label,box=l?rectOf(l):null;
   const pos=box?labelPosition(points,box.width,box.height,labels,allPaths):null;
   if(pos&&box)labels.push({...box,x:pos.x,y:pos.y});
   changes.push({edge,points,label:l,labelAt:pos?{x:pos.x,y:pos.y}:undefined});
  }
  if(changes.length)service(m,"commandStack").execute("sdd.routeArrows",{changes});
  const unresolved=edges.length-changes.length;
  setNotice(unresolved?("Перестроено "+changes.length+" соединений. Остальные "+unresolved+" оставлены без изменений: недостаточно места или тип соединения не поддерживается."):"Стрелки перестроены в обход блоков. Ctrl+Z отменяет всю операцию.");
 });}

 async function openRuntime(){if(dirtyRef.current&&!await saveDraft())return;setRuntimeOpen(true);}
 function changeName(name:string){const next={...current.current,name};current.current=next;setDraft(next);updateDirty(true);schedule();}
 function execute(fn:(m:Modeler)=>void){const m=model.current;if(!m||!ready||busy)return;try{setError("");fn(m);refresh(x=>x+1);}catch(e){setError(message(e));}}
 function shape(m:Modeler,b:Block){const factory=service(m,"elementFactory");const e=b.type==="bpmn:Participant"?factory.createParticipantShape():factory.createShape({type:b.type,...(b.type==="bpmn:SubProcess"?{isExpanded:false}:{}),...(b.eventDefinitionType?{eventDefinitionType:b.eventDefinitionType}:{})});if(b.kind){for(const [key,value] of Object.entries(defaults(b.kind)))e.businessObject.set("sdd:"+key,value);e.businessObject.set("name",b.label);}return e;}
 function place(event:ReactMouseEvent|ReactDragEvent,b:Block){execute(m=>service(m,"create").start(event.nativeEvent,shape(m,b)));}
 function append(b:Block){execute(m=>{if(!selected||!canAppend)return;const e=service(m,"autoPlace").append(selected,shape(m,b));service(m,"selection").select(e);setSelected(e);});}
 const canAppend=!!selected&&(/Task$|Event$|Gateway$|SubProcess$|CallActivity$/.test(selected.type))&&selected.type!=="bpmn:EndEvent";
 function update(props:Record<string,unknown>){execute(m=>{if(selected)service(m,"modeling").updateProperties(selected,props);});}
 function attr(key:keyof TaskAttributes,value:string){update({["sdd:"+key]:value});}
 function redirect(targetId:string){execute(m=>{if(!selected||selected.type!=="bpmn:SequenceFlow")return;const target=service(m,"elementRegistry").get(targetId);if(!target||target.type==="bpmn:StartEvent"||target===selected.source)return;const permitted=service(m,"rules").allowed("connection.reconnectEnd",{connection:selected,source:selected.source,target});if(!permitted){setError("Такое соединение BPMN недопустимо.");return;}service(m,"modeling").reconnectEnd(selected,target,{x:(target.x??0)+(target.width??0)/2,y:(target.y??0)+(target.height??0)/2});});}
 function applyQuickCondition(preset:string){
  if(!preset)return;
  const [port,value]=preset.split(":");
  if(!selected||selected.type!=="bpmn:SequenceFlow"||selected.source?.type!=="bpmn:ExclusiveGateway"){setError("Условие задаётся на выходе из развилки «Решение».");return;}
  if(selected.source.businessObject.default?.id===selected.id){setError("Сначала снимите отметку «Ветка по умолчанию».");return;}
  let field="";try{field=readCondition(text(selected.businessObject,"sdd:condition"))?.field??"";}catch{/* require explicit mapping */}
  if(!field){
   const upstream=selected.source.incoming?.map(e=>e.source).filter((e):e is Element=>!!e)??[];
   const refs=upstream.flatMap(e=>{const op=getOperation(text(e.businessObject,"sdd:operationKey"));if(!op?.outputs.includes(port))return [];try{const raw=text(e.businessObject,"sdd:outputMappings");if(raw){const rows=JSON.parse(raw);const found=rows.find((x:{port:string;target:string})=>x.port===port);if(found?.target)return [String(found.target)];}}catch{return [];}return [e.id+"."+port];});
   if(refs.length!==1){setTechnical(true);setError("Укажите источник решения в подробностях перехода: на предыдущем шаге нет однозначного результата.");return;}field=refs[0];
  }
  const labels:Record<string,string>={APPROVE:"Принять",REWORK:"На доработку",REJECT:"Отказ",PASS:"Успех",FAIL:"Ошибка"};
  update({"sdd:condition":JSON.stringify({field,operator:"eq",value}),name:labels[value]??value});
 }
 function changeKind(kind:Kind){execute(m=>{
  if(!selected||!isTask(selected))return;
  const attrs=Object.fromEntries(attributeKeys.map(k=>[k,text(selected.businessObject,"sdd:"+k)])) as TaskAttributes;
  const opKey=operationForKind(attrs.operationKey,kind);
  if(opKey===null){setError("Ревью и утверждение — решения человека. Для работы цифрового двойника добавьте отдельный шаг подготовки результата.");return;}
  const target=kind==="HUMAN"?"bpmn:UserTask":"bpmn:ServiceTask";
  const prior=getOperation(attrs.operationKey),nextOp=getOperation(opKey);
  const samePorts=!!prior&&!!nextOp&&prior.inputs.join("|")===nextOp.inputs.join("|")&&prior.outputs.join("|")===nextOp.outputs.join("|");
  const e=selected.type===target?selected:service(m,"bpmnReplace").replaceElement(selected,{type:target});
  const next={...attrs,executorKind:kind,operationKey:opKey,operationRevision:"1",settings:samePorts?attrs.settings:"{}",inputMappings:samePorts?attrs.inputMappings:"[]",outputMappings:samePorts?attrs.outputMappings:""};
  service(m,"modeling").updateProperties(e,Object.fromEntries(Object.entries(next).map(([k,v])=>["sdd:"+k,v])));
  service(m,"selection").select(e);setSelected(e);
 });}
 function setOperation(key:string){
  const old=selected?getOperation(text(selected.businessObject,"sdd:operationKey")):undefined,next=getOperation(key);
  const same=!!old&&!!next&&old.inputs.join("|")===next.inputs.join("|")&&old.outputs.join("|")===next.outputs.join("|");
  update({"sdd:operationKey":key,"sdd:operationRevision":"1","sdd:settings":"{}",...(!same?{"sdd:inputMappings":"[]","sdd:outputMappings":""}:{})});
 }
 async function importFile(event:ChangeEvent<HTMLInputElement>){const picked=event.target.files?.[0];event.target.value="";if(!picked)return;try{if(picked.size>240000)throw Error("Файл слишком большой.");await open(await picked.text(),{id:emptyId(),name:picked.name.replace(/\.bpmn$|\.xml$/i,""),templateId:null});}catch(e){setError(message(e));}}
 async function exportDiagram(){const m=model.current;if(!m)return;try{exportFile(await xmlOf(m),draft.name);}catch(e){setError(message(e));}}
 function validate(){execute(m=>{
  const all=service(m,"elementRegistry").getAll().filter(e=>!e.labelTarget);
  const result:Issue[]=[];
  if(!all.some(e=>e.type==="bpmn:StartEvent"))result.push({id:"",message:"Добавьте начало процесса."});
  if(!all.some(e=>e.type==="bpmn:EndEvent"))result.push({id:"",message:"Добавьте завершение процесса."});
  const geometry=routingGeometry(m);
  for(const edge of geometry.edges){const pts=edge.waypoints??[];if(pts.some((pt,i)=>i>0&&geometry.obstacles.some(o=>o.id!==edge.source?.id&&o.id!==edge.target?.id&&!o.id.startsWith(edge.source?.id+"_label")&&!o.id.startsWith(edge.target?.id+"_label")&&segmentHits(pts[i-1],pt,o))))result.push({id:edge.id,message:"Соединение проходит через элемент или не ортогонально: воспользуйтесь кнопкой «Упорядочить стрелки»."});}
  for(const e of all){
   const b=e.businessObject;
   if(isTask(e)){for(const issue of taskIssues(text(b,"sdd:executorKind"),text(b,"sdd:roleKey"),text(b,"sdd:operationKey"),text(b,"sdd:inputMappings"),text(b,"sdd:outputName")))result.push({id:e.id,message:(b.name||e.id)+": "+issue});}
   if(e.type==="bpmn:ExclusiveGateway"&&(e.outgoing??[]).length>1){for(const edge of e.outgoing??[]){if(b.default?.id===edge.id)continue;try{const c=readCondition(text(edge.businessObject,"sdd:condition"));if(!c||!c.field.trim()||(c.operator!=="exists"&&!c.value.trim()))throw Error();}catch{result.push({id:edge.id,message:"Укажите условие ветки: "+(edge.businessObject.name||edge.id)});}}}
  }
  setIssues(result);setNotice(result.length?"Найдены замечания к черновику.":"Локальная проверка черновика пройдена. Публикация и исполнение не подключены.");
 });}
 async function openSaved(row:Draft){setLibraryBusy(true);try{
  if(dirtyRef.current&&!await saveDraft())return false;
  const full=connection.current?await getDraft(connection.current,row.id):row;
  return await open(full.xml,{id:full.id,name:full.name,templateId:full.templateId,groupId:full.groupId,templateRevision:full.templateRevision,version:full.version,sha256:full.sha256},true);
 }catch(e){setError(connection.current?errorText(e):message(e));return false;}finally{setLibraryBusy(false);}}
 async function cloneTemplate(t:Template,bmad=false){if(libraryBusy||busy)return;setLibraryBusy(true);try{
  if(dirtyRef.current&&!await saveDraft())return;
  const conn=connection.current;
  if(conn){
   const key=t.id+(bmad?"-bmad":"");const old=cloneRequest.current;const id=old&&old.template===key&&old.revision===t.revision?old.id:emptyId();
   cloneRequest.current={template:key,revision:t.revision,id};
   const row=await cloneDraft(conn,id,t.id,t.revision,bmad?methodRevision:undefined);const rows=await listDrafts(conn);savedRef.current=rows;setSaved(rows);cloneRequest.current=null;setTrail([]);await openSaved(row);
  }else{
   const groupId=emptyId(),now=new Date().toISOString();const rows=packageIds(t.id).map((id,i)=>{const x=templateById(id);return {id:i===0?groupId:emptyId(),name:x.name,xml:x.xml,templateId:id,groupId,templateRevision:x.revision,updatedAt:now};});
   persistMany(rows);setTrail([]);await openSaved(rows[0]);
  }
 }catch(e){setError(message(e));}finally{setLibraryBusy(false);}}
 async function newBlank(){setTrail([]);await open(undefined,{id:emptyId(),name:"Новый процесс",templateId:null});}
 async function backToLibrary(){if(dirtyRef.current){await saveDraft();if(dirtyRef.current)return;}setLibrary(true);}
 async function openChildByKey(key:string){const group=current.current.groupId;if(!group){setError("Создайте полный пакет из библиотеки, чтобы редактировать связанные подпроцессы.");return;}
  const child=(connection.current?savedRef.current:readLocal()).find(x=>x.groupId===group&&x.templateId===key);if(!child){setError("В этой копии нет выбранного подпроцесса. Исходный шаблон не изменён.");return;}
  const parent=current.current.id;if(await openSaved(child))setTrail(old=>[...old,parent]);
 }
 openChildRef.current=key=>void openChildByKey(key);
 async function openChild(){if(selected?.type==="bpmn:CallActivity")await openChildByKey(text(selected.businessObject,"calledElement"));}
 async function backToParent(){const parent=(connection.current?savedRef.current:readLocal()).find(x=>x.id===trail.at(-1));if(parent&&await openSaved(parent))setTrail(old=>old.slice(0,-1));}
 function focus(id:string){execute(m=>{const e=service(m,"elementRegistry").get(id);if(e){if(view==="native")service(m,"canvas").scrollToElement(e);service(m,"selection").select(e);setSelected(e);setProperties(true);}});}
 useEffect(()=>{
  if(!initialTarget||!ready||directoryLoading||busy||initialOpened.current)return;
  initialOpened.current=true;
  const row=savedRef.current.find(d=>d.id===initialTarget.draftId);
  if(!row||row.version!==initialTarget.version){setError("Редакция изменилась. Вернитесь в настройки согласований и обновите список.");return;}
  void openSaved(row).then(ok=>{if(!ok)return;requestAnimationFrame(()=>{
    const m=model.current;if(!m)return;
    if(!initialTarget.activityId){service(m,"canvas").resized();return;}
    const element=service(m,"elementRegistry").get(initialTarget.activityId);
    if(!element){setError("Шаг не найден в текущей редакции.");return;}
    service(m,"canvas").resized();service(m,"canvas").scrollToElement(element);service(m,"selection").select(element);setSelected(element);setProperties(true);
  });});
 },[ready,directoryLoading,busy,initialTarget]);
 async function goApprovals(){if(guardSettings&&!window.confirm("В настройках команды есть несохранённые изменения. Перейти без сохранения?"))return;if(dirtyRef.current&&!await saveDraft())return;onApprovals?.();}
 function showDiagramMode(mode:"diagram"|"lanes"|"native"){setView(mode);requestAnimationFrame(()=>{const m=model.current;if(m){service(m,"canvas").resized();colorRoles(m);readableFit(m);if(selected)service(m,"canvas").scrollToElement(selected);}});}
 function showDiagram(){showDiagramMode("native");}
 function showRoute(){setView("route");setTechnical(false);}
 async function removeLocal(id:string){
  if(dirtyRef.current){setError("Сначала сохраните или откройте другой черновик.");return;}
  if(!window.confirm("Убрать сохранённую копию и её подпроцессы?"))return;
  try{const conn=connection.current;if(conn){
    const row=savedRef.current.find(x=>x.id===id);if(!row||row.version===undefined)throw Error("Черновик не найден.");
    const root=row.groupId??row.id,rows=savedRef.current.filter(x=>(x.groupId??x.id)===root);
    const expected=Object.fromEntries(rows.map(x=>[x.id,x.version??-1]));
    await archivePackage(conn,root,expected);
    const next=await listDrafts(conn);savedRef.current=next;setSaved(next);
   }else{
    const row=readLocal().find(x=>x.id===id),next=readLocal().filter(x=>row?.groupId?x.groupId!==row.groupId:x.id!==id);
    localStorage.setItem(storageKey("index"),JSON.stringify(next));savedRef.current=next;setSaved(next);
   }
  }catch(e){setError(connection.current?errorText(e):message(e));}
 }
 async function showHistory(){const conn=connection.current;if(!conn||current.current.version===undefined)return;try{setHistory(await listRevisions(conn,current.current.id));}catch(e){setError(errorText(e));}}
 async function restoreRevision(version:number){const conn=connection.current;if(!conn)return;if(!window.confirm("Восстановить эту редакцию как новый черновик?"))return;try{
  if(dirtyRef.current&&!await saveDraft())return;
  const row=await getRevision(conn,current.current.id,version),next={...current.current,name:row.name};
  await open(row.xml,next,false);setHistory(null);
 }catch(e){setError(errorText(e));}}
 async function reloadConflict(){const conn=connection.current;if(!conn||!window.confirm("Отказаться от несохранённых локальных изменений и открыть серверную редакцию? При необходимости сначала экспортируйте схему."))return;
  try{const row=await getDraft(conn,current.current.id);updateDirty(false);setConflict(false);
   if(!await open(row.xml,{id:row.id,name:row.name,templateId:row.templateId,groupId:row.groupId,templateRevision:row.templateRevision,version:row.version,sha256:row.sha256},true))updateDirty(true);
  }catch(e){setError(errorText(e));}
 }
 const bo=selected?.businessObject;
 const kind=selected&&isTask(selected)?kindOf(selected):null;
 const operation=bo&&kind?getOperation(text(bo,"sdd:operationKey")):undefined;
 let mappings:Mapping[]=[];let condition:Condition|null=null;let settings:Record<string,unknown>={};let malformed=false;
 let outputMappings:{port:string;target:string}[]=[];
 if(bo)try{const raw=text(bo,"sdd:outputMappings");if(raw){const parsed=JSON.parse(raw);if(!Array.isArray(parsed)||parsed.some(x=>!x||typeof x.port!=="string"||typeof x.target!=="string"))throw Error();outputMappings=parsed;}}catch{malformed=true;}
 function outputTarget(port:string){return outputMappings.find(x=>x.port===port)?.target??(selected?.id+"."+port);}
 function setOutputTarget(port:string,target:string){if(operation)attr("outputMappings",JSON.stringify(operation.outputs.map(p=>({port:p,target:p===port?target:outputTarget(p)}))));}
 if(bo)try{mappings=readMappings(text(bo,"sdd:inputMappings"));condition=readCondition(text(bo,"sdd:condition"));const raw=text(bo,"sdd:settings");if(raw){const parsed=JSON.parse(raw);if(!parsed||Array.isArray(parsed)||typeof parsed!=="object")throw Error();settings=parsed;}}catch{malformed=true;}
 const engine=model.current;
 const groupRows=draft.groupId?saved.filter(x=>x.groupId===draft.groupId):[];
 const sourceMeta=draft.templateId?templates.find(x=>x.id===draft.templateId):undefined;
 const elements=engine&&ready?visibleElements(engine).filter(e=>!e.labelTarget):[];
 const projection=view==="lanes"||view==="diagram";
 const nativeDiagram=view==="native";
 const routeNodes:RouteNode[]=elements.filter(e=>/Task$|Event$|Gateway$|SubProcess$|CallActivity$/.test(e.type)).map(e=>({id:e.id,type:e.type,name:e.businessObject.name??"",kind:isTask(e)?kindOf(e):"",role:text(e.businessObject,"sdd:roleKey"),operation:text(e.businessObject,"sdd:operationKey"),output:text(e.businessObject,"sdd:outputName"),child:e.type==="bpmn:CallActivity"?text(e.businessObject,"calledElement"):undefined}));
 const routeEdges:RouteEdge[]=elements.filter(e=>e.type==="bpmn:SequenceFlow"&&e.source&&e.target).map(e=>({id:e.id,from:e.source!.id,to:e.target!.id,type:e.type,name:e.businessObject.name??"",condition:text(e.businessObject,"sdd:condition"),isDefault:e.source?.businessObject.default?.id===e.id}));
 const {nodes:projectionNodes,edges:projectionEdges}=diagramElements(elements);
 const usedRoleIcons=[...new Set(projectionNodes.filter(n=>n.kind==="AGENT"||n.kind==="HUMAN").map(n=>n.role||"unassigned"))];
 return <><div hidden={runtimeOpen}>
  <EngineeringCenter c={server} routeRevision={library?"library":draft.id+":"+tick+":"+draft.name} onGuard={setGuardSettings} wide={!library&&wide} canManageSkills={canManageSkills} draftName={library?undefined:draft.name} onChangeTeam={library?onChangeTeam:undefined} stage={typeof settings.artifactType==="string"?settings.artifactType:undefined}
    draft={!server||library?undefined:async()=>{
     const m=model.current;
     if(!m||!ready||busy)throw Error("Дождитесь загрузки процесса");
     const group=draft.groupId??draft.id;
     const rows=await Promise.all(saved.filter(r=>(r.groupId??r.id)===group&&r.id!==draft.id).map(r=>r.xml?r:getDraft(server,r.id)));
     const current={...draft,xml:await xmlOf(m)};
     const all=[current,...rows],root=all.find(r=>r.id===group)??current;
     const key=root.templateId??root.id;
     return {route:expand(all.map(r=>({key:r.templateId??r.id,xml:r.xml})),key).route,focused:key==="SDD_Pilot_Focused_Overview",name:root.name,
      saved:!dirtyRef.current&&all.every(r=>r.version!=null)?{root:root.id,versions:Object.fromEntries(all.map(r=>[r.id,r.version!]))}:undefined};
    }}>
  <section className={"sdd-modeler "+(wide&&!library?"bpmn-wide":"")} data-revision={tick}>
  <header className="bpmn-heading"><div><span className="eyebrow">Инженерные процессы · BPMN 2.0</span><h1>{library?"Библиотека процессов":draft.name}</h1><p>{library?"Выберите готовый маршрут, затем настройте его для команды.":"Изменения относятся только к этой копии процесса."}</p></div><div className="bpmn-actions">{server&&onApprovals&&<button disabled={busy||libraryBusy} onClick={()=>void goApprovals()}>Настройки согласований</button>}{server&&<button disabled={busy||libraryBusy} onClick={()=>void openRuntime()}>Исполнение</button>}{!library&&<button disabled={busy} onClick={()=>void backToLibrary()}>← Библиотека</button>}<button disabled={busy||!ready||libraryBusy} onClick={()=>void newBlank()}>+ Пустая схема</button><button disabled={busy||!ready} onClick={()=>file.current?.click()}>Импорт BPMN</button><input ref={file} type="file" accept=".bpmn,.xml,application/xml" hidden onChange={importFile}/></div></header>
  {preview?<p className="bpmn-preview-note">Учебные черновики · сохранение в браузере · без публикации и запуска агентов. Только синтетические данные.</p>:<p className="bpmn-preview-note">Команда: {server?.team.name} · Серверные черновики · допуск к исполнению проверяется отдельно.</p>}
  {library&&server?.team.editable&&<p><button type="button" disabled={busy||libraryBusy} onClick={()=>void cloneTemplate(templateById("SDD_Pilot_Focused_Overview"),true)}>Создать процесс SDLC с BMAD</button> Отдельный черновик с четырьмя методиками · версия {methodRevision.slice(0,7)}. Публикация и запуски не меняются.</p>}
  {library&&<TemplateLibrary connection={server} onCopied={()=>{if(server)void listDrafts(server).then(rows=>{savedRef.current=rows;setSaved(rows);}).catch(e=>setError(errorText(e)));}} templates={templates} saved={saved} busy={!ready||busy||libraryBusy||directoryLoading} onClone={t=>void cloneTemplate(t)} onOpen={row=>{setTrail([]);void openSaved(row);}} onDelete={id=>void removeLocal(id)}/>}
  <div hidden={library} className="bpmn-edit-screen">
  <div className="bpmn-breadcrumb"><button onClick={()=>void backToLibrary()}>Все процессы</button>{trail.length>0&&<button onClick={()=>void backToParent()}>← Родительский процесс</button>}<span>{sourceMeta?"Копия шаблона · "+sourceMeta.name:"Пользовательская схема"}</span>{groupRows.length>1&&<label>Подпроцесс<select value={draft.id} onChange={e=>{const row=groupRows.find(x=>x.id===e.target.value);if(row){setTrail([]);void openSaved(row);}}}>{groupRows.map(row=><option key={row.id} value={row.id}>{row.name}</option>)}</select></label>}</div>
  <div className="bpmn-view-tabs"><DiagramModes view={view} change={showDiagramMode} edit/><button className={view==="route"?"active":""} onClick={showRoute}>Маршрут по шагам</button><small>Одна модель · переключение не меняет BPMN</small></div>
  <div className="bpmn-toolbar">
   <input aria-label="Название процесса" disabled={busy} value={draft.name} maxLength={150} onChange={e=>changeName(e.target.value)}/>
   <button title="Отменить" disabled={!ready||busy||!engine||!service(engine,"commandStack").canUndo()} onClick={()=>execute(m=>service(m,"commandStack").undo())}>↶</button>
   <button title="Повторить" disabled={!ready||busy||!engine||!service(engine,"commandStack").canRedo()} onClick={()=>execute(m=>service(m,"commandStack").redo())}>↷</button>
   {nativeDiagram&&<><button title="Уменьшить" onClick={()=>execute(m=>{const c=service(m,"canvas");c.zoom(Math.max(.2,c.zoom()/1.2));})}>−</button>
   <button title="Вписать схему" onClick={()=>execute(m=>{service(m,"canvas").zoom("fit-viewport");})}>Вписать</button>
   <button title="Увеличить" onClick={()=>execute(m=>{const c=service(m,"canvas");c.zoom(Math.min(3,c.zoom()*1.2));})}>+</button>
   <button title="Читаемый масштаб и начало процесса" onClick={()=>execute(readableZoom)}>100%</button>
   <button onClick={()=>execute(goToStart)}>К началу</button>
   <button className="bpmn-tidy" disabled={!ready||busy} title="Перестроить линии в обход блоков, не меняя задачи, условия и назначения" onClick={rerouteArrows}>Упорядочить стрелки</button></>}
   <button title="Показать свойства" onClick={()=>setProperties(x=>!x)}>{properties?"Скрыть свойства":"Свойства"}</button>
   <button title="Развернуть редактор" onClick={()=>setWide(x=>!x)}>{wide?"Свернуть":"На весь экран"}</button>
   <button disabled={!ready||busy} onClick={validate}>Проверить</button>
   <button disabled={!ready||busy||conflict} onClick={()=>void saveDraft()}>Сохранить</button>
   {server&&draft.version!==undefined&&<button onClick={()=>void showHistory()}>История редакций</button>}
   {server&&<button className="primary" disabled={busy||dirty||draft.version===undefined||!!draft.groupId&&draft.id!==draft.groupId} onClick={()=>setPublicationOpen(v=>!v)}>Публикация</button>}
   {conflict&&<button onClick={()=>void reloadConflict()}>Открыть серверную редакцию</button>}
   <button className="primary" disabled={!ready||busy} onClick={()=>void exportDiagram()}>Экспорт BPMN</button>
  </div>
  {view!=="route"&&<div className="bpmn-diagram-legend"><span><i className="legend-agent"/> Цифровой двойник</span><span><i className="legend-human"/> Человек</span><span><i className="legend-service"/> Автоматически</span><span><i className="legend-stage"/> Подпроцесс</span>{usedRoleIcons.length>0&&<details className="bpmn-role-key"><summary>Иконки ролей ({usedRoleIcons.length})</summary><div>{usedRoleIcons.map(key=>{const role=roleVisuals[key]??roleVisuals.unassigned;return <span key={key}><svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={role.path}/></svg>{role.label}</span>;})}</div></details>}<small>{projection?"Автоматическое представление · без изменения XML":"Исходная раскладка · свободное перетаскивание"}</small></div>}
  {server&&publicationOpen&&<PublicationPanel key={draft.id} connection={server} draftId={draft.id} version={draft.version} dirty={dirty} onClose={()=>setPublicationOpen(false)} onFocus={(activity,child)=>{if(!child||child===draft.id){focus(activity);return;}const row=savedRef.current.find(x=>x.id===child);if(row)void openSaved(row).then(ok=>{if(ok)requestAnimationFrame(()=>{const m=model.current,e=m?service(m,"elementRegistry").get(activity):undefined;if(m&&e){service(m,"canvas").scrollToElement(e);service(m,"selection").select(e);setSelected(e);}});});}}/>}
  <datalist id="bpmn-input-sources">{Array.from(new Set(["story","task","context","feedback","previousRevision",...(ready&&engine?service(engine,"elementRegistry").getAll().filter(x=>isTask(x)).flatMap(x=>[text(x.businessObject,"sdd:outputName"),...outputReferences(x)]).filter(Boolean):[])])).map(value=><option key={value} value={value}/>)}</datalist>
  <div className={"bpmn-editor "+(!properties?"without-properties ":"")+(view==="route"?"route-mode":projection?"projection-mode":"")}>
   {view==="route"&&<BusinessRoute nodes={routeNodes} edges={routeEdges} selected={selected?.id??null} onSelect={focus} onOpenChild={id=>void openChildByKey(id)} onShowDiagram={showDiagram} disabled={busy}/>}
   {projection&&<RoleDiagram key={draft.id+"|"+view} nodes={projectionNodes} edges={projectionEdges} withLanes={view==="lanes"} selected={selected?.id??null} onSelect={focus} onOpenChild={id=>void openChildByKey(id)} onNative={showDiagram}/>}
   <aside className="bpmn-palette" hidden={!nativeDiagram}><strong>Элементы</strong><small>Потяните на схему или нажмите и разместите.</small>{[...blocks,...(advanced?extraBlocks:[])].map((b,i)=><button key={i} draggable disabled={!ready||busy} onDragStart={e=>place(e,b)} onClick={e=>place(e,b)}><span aria-hidden>{b.icon}</span>{b.label}</button>)}<button disabled={!ready||busy} onClick={e=>execute(m=>service(m,"globalConnect").start(e.nativeEvent))}>↗ Соединить</button><label className="bpmn-switch"><input type="checkbox" checked={advanced} onChange={e=>setAdvanced(e.target.checked)}/> Все элементы BPMN</label><small>Контекстные значки у блока: связи, тип, удаление. Дорожки — через пул и контекстную панель.</small></aside>
   <div className={"bpmn-canvas-wrap "+(advanced?"show-native":"")}><div ref={host} className="bpmn-canvas" aria-label="Редактор BPMN"/>{!ready&&<p className="bpmn-loading">Подготовка редактора…</p>}</div>
   <aside className="bpmn-properties" hidden={!properties}>
    <strong>Настройка шага</strong>{!selected||!bo?<p className="muted">Выберите элемент на схеме.</p>:<>
     <label>Название<input value={bo.name??""} maxLength={200} onChange={e=>update({name:e.target.value})}/></label>
     <small className="muted">{kind==="HUMAN"?"Человеческое задание":kind==="AGENT"?"Работа цифрового специалиста":kind==="SERVICE"?"Автоматическая операция":selected.type==="bpmn:CallActivity"?"Подпроцесс":selected.type==="bpmn:SequenceFlow"?"Переход":"Элемент BPMN"}</small>
     {canAppend&&<><label>{selected.outgoing?.length?"Добавить ветку":"Следующий шаг"}<select value="" onChange={e=>{const b=blocks[Number(e.target.value)];if(b)append(b);}}><option value="">+ Добавить со стрелкой</option>{blocks.map((b,i)=>b.type==="bpmn:StartEvent"||b.type==="bpmn:DataObjectReference"?null:<option key={i} value={i}>{b.label}</option>)}</select></label></>}
     {kind&&<>
      <label>Исполнитель<select value={kind} onChange={e=>changeKind(e.target.value as Kind)}><option value="HUMAN">Человек</option><option value="AGENT">Цифровой двойник</option><option value="SERVICE">Автоматическая операция</option></select></label>
      <label>Роль<select value={text(bo,"sdd:roleKey")} onChange={e=>attr("roleKey",e.target.value)}><option value="">Выбрать роль</option>{supportedRoles(kind).map(([id,label])=><option key={id} value={id}>{label}</option>)}</select></label>
      {<label>{kind==="HUMAN"?"Вид работы":kind==="AGENT"?"Работа двойника":"Действие"}<select value={text(bo,"sdd:operationKey")} onChange={e=>setOperation(e.target.value)}><option value="">Выбрать действие</option>{Array.from(new Set(catalog.filter(o=>o.kinds.includes(kind)).map(o=>o.provider))).map(provider=><optgroup key={provider} label={provider}>{catalog.filter(o=>o.provider===provider&&o.kinds.includes(kind)).map(o=><option key={o.key} value={o.key}>{o.title}</option>)}</optgroup>)}</select></label>}
      {typeof settings.bmadMethod==="string"&&<p>Методика BPMN · BMAD {settings.bmadMethod}<button type="button" onClick={()=>{const s={...settings};delete s.bmadMethod;attr("settings",JSON.stringify(s));}}>Вернуть выбор по DMN</button></p>}
      {server&&operation&&typeof settings.artifactType==="string"&&<button type="button" onClick={()=>{
       const panel=host.current?.closest(".sdd-modeler")?.querySelector<HTMLDetailsElement>("details.decisions");
       if(panel){panel.open=true;panel.scrollIntoView({block:"start"});}
      }}>Правила этапа и симулятор</button>}
      {operation&&["agent.rework","agent.integrate","collective.review","collective.integrate"].includes(operation.key)&&<details>
       <summary>Обработка ответа модели</summary>
       {([
        ["maxAttempts","Всего попыток",3,[1,2,3,4,5]],
        ["autoCorrections","Автоисправлений",1,[0,1,2]],
        ["retryTokens","Токенов на повторный ответ",8192,[256,512,1024,2048,4096,8192]]
       ] as const).map(([key,title,initial,choices])=><label key={key}>{title}
        <select value={String(settings[key]??initial)} onChange={e=>attr("settings",JSON.stringify({...settings,[key]:e.target.value}))}>
         {choices.map(n=><option key={n} value={n}>{n}</option>)}
        </select></label>)}
       <small>Первый вызов входит в общий лимит. При повторении ошибки автоматические вызовы прекращаются. Действует меньший из лимитов шага и модели.</small>
      </details>}
      {operation?.key==="stage.register"&&<fieldset>
       <legend>Куда можно передать замечания</legend>
       <p>После итогового решения документ переходит к обязательным согласованиям. На ревью поступает новая редакция.</p>
       <label><input type="checkbox" checked={settings.destinations===undefined} onChange={e=>{
        const next={...settings};if(e.target.checked)delete next.destinations;else next.destinations="NONE";
        attr("settings",JSON.stringify(next));
       }}/>Все доступные следующие этапы</label>
       {settings.destinations!==undefined&&Object.entries(artifactNames).filter(([id])=>id!==settings.artifactType).map(([id,name])=>{
        const selected=new Set(String(settings.destinations).split(",").filter(x=>x!=="NONE"));
        return <label key={id}><input type="checkbox" checked={selected.has(id)} onChange={e=>{
         if(e.target.checked)selected.add(id);else selected.delete(id);
         attr("settings",JSON.stringify({...settings,destinations:[...selected].join(",")||"NONE"}));
        }}/>{name}</label>;
       })}
       <small>При согласовании доступны только последующие этапы маршрута, которые ещё не начались. Пустой список запрещает передачу.</small>
      </fieldset>}
      {operation?.key==="stage.receive"&&<p>Исполнитель получит замечания из принятых редакций перед подготовкой документа.</p>}
      {operation&&["human.review","human.decide"].includes(operation.key)&&<fieldset>
       <legend>Внешнее согласование</legend>
       <label><input type="checkbox" checked={settings.externalApproval==="REQUIRED"} disabled={malformed} onChange={event=>{
        const next={...settings};
        if(event.target.checked)next.externalApproval="REQUIRED";else delete next.externalApproval;
        attr("settings",JSON.stringify(next));
       }}/> Требовать подпись внешнего согласующего и проверку CI</label>
       <small>Для публикации нужны два разных открытых ключа. Отклонить документ или вернуть его на доработку можно без подписей.</small>
      </fieldset>}
      {operation?.key==="knowledge.pin"&&<StorySettings settings={settings} onChange={next=>attr("settings",JSON.stringify(next))}/>}
      <label>Что нужно сделать<textarea rows={3} maxLength={3000} value={text(bo,"sdd:instruction")} onChange={e=>attr("instruction",e.target.value)}/></label>
      <label>Результат<input value={text(bo,"sdd:outputName")} maxLength={200} onChange={e=>attr("outputName",e.target.value)}/></label>
      <button className="text-button" onClick={()=>setTechnical(v=>!v)}>{technical?"Скрыть технические настройки":"Дополнительные настройки"}</button>
      {technical&&<><details><summary>Входные данные и связи</summary>{operation&&<><small className="muted">Каталог v{operation.version} · {operation.key.startsWith("stage.")?"Доступно в BPMN v5":operation.availability==="EXISTING_COMPONENT"?"Сервис существует; BPMN-адаптер не подключён":"Интеграция запланирована"}</small>
      {operation.inputs.map(port=><label key={port}>Вход: {port}<input list="bpmn-input-sources" placeholder="Имя результата / источник" maxLength={200} value={mappings.find(x=>x.port===port)?.source??""} onChange={e=>{const value=e.target.value;attr("inputMappings",JSON.stringify([...mappings.filter(x=>x.port!==port),...(value?[{port,source:value}]:[])]));}}/></label>)}</>}
      {operation&&<><strong>Выходные данные</strong>{operation.outputs.map(port=><label key={port}>{port}<input value={outputTarget(port)} onChange={e=>setOutputTarget(port,e.target.value)} maxLength={150}/></label>)}</>}</details>
      <details><summary>Дополнительные настройки</summary>
      <label>Связь с задачей Kaneo<select value={text(bo,"sdd:taskBinding")} onChange={e=>attr("taskBinding",e.target.value)}><option value="">Не настроено</option><option value="EXISTING">Текущая задача</option><option value="CREATE_CHILD">Новая связанная задача</option>{kind==="SERVICE"&&<option value="NONE_TECHNICAL">Техническое действие</option>}</select></label>
      <label>Подключение (логическое имя)<input maxLength={128} value={text(bo,"sdd:connectionRef")} onChange={e=>attr("connectionRef",e.target.value)}/></label>
      {operation?.fields.map(f=><label key={f.key}>{f.label}<input maxLength={200} value={String(settings[f.key]??"")} onChange={e=>attr("settings",JSON.stringify({...settings,[f.key]:e.target.value}))}/></label>)}
      </details></>}
     </>}
     {selected.type==="bpmn:CallActivity"&&<>
      <label>Шаблон подпроцесса<select value={text(bo,"calledElement")} onChange={e=>update({calledElement:e.target.value})}><option value="">Не выбран</option>{templates.map(t=><option key={t.id} value={t.id}>{templateNames[t.id]??t.id}</option>)}</select></label>
      <button className="primary" disabled={!draft.groupId||!groupRows.some(t=>t.templateId===text(bo,"calledElement"))} onClick={()=>void openChild()}>Открыть подпроцесс этой копии →</button>
      <small>Переход к связанной локальной копии, без повторного клонирования шаблона.</small>
      <details open><summary>Контракт подпроцесса</summary>
       <label>Входы (порт → источник)<textarea rows={4} maxLength={12000} value={text(bo,"sdd:callInputs")||"[]"} onChange={e=>update({"sdd:callInputs":e.target.value})}/></label>
       <label>Выходы (порт → переменная)<textarea rows={4} maxLength={12000} value={text(bo,"sdd:callOutputs")||"[]"} onChange={e=>update({"sdd:callOutputs":e.target.value})}/></label>
       <small>JSON-массив объектов port/source либо port/target. Сервер проверит сопоставления при публикации.</small>
      </details>
     </>}
     {selected.type==="bpmn:SequenceFlow"&&<><strong>Куда передать результат</strong><label>Следующий шаг<select value={selected.target?.id??""} onChange={e=>redirect(e.target.value)}>{routeNodes.filter(n=>n.type!=="bpmn:StartEvent"&&n.id!==selected.source?.id).map(n=><option key={n.id} value={n.id}>{n.name||n.type}</option>)}</select></label><strong>Условие перехода</strong><label>Быстрое условие<select value="" onChange={e=>applyQuickCondition(e.target.value)}><option value="">Выбрать типовое…</option><option value="decision:APPROVE">Решение: принять</option><option value="decision:REWORK">Решение: на доработку</option><option value="decision:REJECT">Решение: отказ</option><option value="verdict:PASS">Проверка успешна</option><option value="verdict:FAIL">Проверка не прошла</option></select></label><button className="text-button" onClick={()=>setTechnical(v=>!v)}>{technical?"Скрыть подробности":"Уточнить условие"}</button>{technical&&<><datalist id="bpmn-condition-fields">{["decision","verdict","outcome",...(engine&&ready?service(engine,"elementRegistry").getAll().filter(isTask).flatMap(outputReferences):[]),...catalog.flatMap(o=>o.outputs)].filter((v,i,a)=>a.indexOf(v)===i).map(v=><option key={v} value={v}/>)}</datalist><label>Поле результата<input list="bpmn-condition-fields" value={condition?.field??""} placeholder="decision / verdict" onChange={e=>update({"sdd:condition":JSON.stringify({...condition,field:e.target.value,operator:condition?.operator??"eq",value:condition?.value??""})})}/></label><label>Сравнение<select value={condition?.operator??"eq"} onChange={e=>update({"sdd:condition":JSON.stringify({field:condition?.field??"",operator:e.target.value,value:condition?.value??""})})}><option value="eq">Равно</option><option value="neq">Не равно</option><option value="exists">Есть значение</option></select></label><label>Значение<input value={condition?.value??""} onChange={e=>update({"sdd:condition":JSON.stringify({field:condition?.field??"",operator:condition?.operator??"eq",value:e.target.value})})}/></label></>}{selected.source?.type==="bpmn:ExclusiveGateway"&&<label className="bpmn-switch"><input type="checkbox" checked={selected.source.businessObject.default?.id===selected.id} onChange={e=>execute(m=>service(m,"modeling").updateProperties(selected.source!,{default:e.target.checked?bo:undefined}))}/> Ветка по умолчанию</label>}</>}
     {selected.type==="bpmn:EndEvent"&&<label>Итог<select value={text(bo,"sdd:endOutcome")||"SUCCESS"} onChange={e=>update({"sdd:endOutcome":e.target.value})}><option value="SUCCESS">Успешное завершение</option><option value="STOPPED">Остановлено без готовности</option></select></label>}
     {malformed&&<p className="notice error">Некорректные расширенные свойства импортированной схемы.</p>}
     <button onClick={()=>execute(m=>service(m,"modeling").removeElements([selected]))}>Удалить элемент</button>
    </>}
   </aside>
  </div>
  <footer className="bpmn-foot"><span>{busy?"Загрузка…":dirty?"Есть изменения":"Готово"} · {notice}</span><span>Черновик · не исполняется</span></footer>
  </div>
  {error&&<p className="notice error" role="alert">{error}</p>}
  {history&&<section className="panel"><div className="panel-heading"><h3>История сохранений</h3><button onClick={()=>setHistory(null)}>Закрыть</button></div>{history.map(row=><div key={row.version} className="draft-row"><span>Ред. {row.version} · {row.name} · {row.author} · {row.createdAt.slice(0,16).replace("T"," ")}</span><button disabled={row.version===draft.version||busy} onClick={()=>void restoreRevision(row.version)}>Восстановить</button></div>)}</section>}
  {issues.length>0&&<section className="panel"><h3>Замечания ({issues.length})</h3>{issues.map((i,n)=><div key={n} className="bpmn-issue"><span>{i.message}</span>{i.id&&<button onClick={()=>focus(i.id)}>Показать</button>}</div>)}</section>}
 </section></EngineeringCenter></div>{runtimeOpen&&server&&<RuntimePanel connection={server} onClose={()=>setRuntimeOpen(false)}/>}</>;
}
