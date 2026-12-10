import {useEffect,useRef,useState,type ChangeEvent,type MouseEvent as ReactMouseEvent,type DragEvent as ReactDragEvent} from "react";
import Modeler from "bpmn-js/lib/Modeler";
import "bpmn-js/dist/assets/diagram-js.css";
import "bpmn-js/dist/assets/bpmn-js.css";
import "bpmn-js/dist/assets/bpmn-font/css/bpmn.css";
import moddle from "./sdd-moddle.json";
import {catalog,roles,supportedRoles,getOperation,readMappings,readCondition,taskIssues,type Kind,type Mapping,type Condition} from "./catalog";
import {attributeKeys,defaults,checkXmlText,filename,storageKey,nonExecutableXml,type TaskAttributes} from "./editor-utils";
import "./designer.css";

// Narrow interfaces at the modeler boundary; runtime behavior is provided by bpmn-js.
type BO={get(key:string):unknown;set(key:string,value:unknown):void;$type:string;name?:string;default?:BO;id:string};
type Element={id:string;type:string;businessObject:BO;source?:Element;target?:Element;parent?:Element;incoming?:Element[];outgoing?:Element[];labelTarget?:Element};
type Canvas={zoom(value?:number|"fit-viewport"):number;resized():void;scrollToElement(e:Element):void;getRootElement():Element};
type Modeling={updateProperties(e:Element,props:Record<string,unknown>):void;removeElements(e:Element[]):void};
type Factory={createShape(props:Record<string,unknown>):Element;createParticipantShape():Element};
type Services={canvas:Canvas;modeling:Modeling;elementFactory:Factory;create:{start(event:Event,shape:Element):void};autoPlace:{append(source:Element,shape:Element):Element};selection:{select(element:Element|null):void;get():Element[]};elementRegistry:{get(id:string):Element|undefined;getAll():Element[]};commandStack:{undo():void;redo():void;canUndo():boolean;canRedo():boolean};bpmnReplace:{replaceElement(e:Element,target:{type:string}):Element};globalConnect:{start(event:Event):void}};
const service=<K extends keyof Services>(modeler:Modeler,key:K)=>modeler.get(key) as Services[K];
const text=(bo:BO,key:string)=>String(bo.get(key)??"");
const isTask=(e:Element)=>/Task$/.test(e.type);
const kindOf=(e:Element):Kind=>{const s=text(e.businessObject,"sdd:executorKind");return e.type==="bpmn:UserTask"?"HUMAN":s==="AGENT"?"AGENT":"SERVICE";};
const templates=Object.entries(import.meta.glob("../../../../architecture/bpmn/*.bpmn",{query:"?raw",import:"default",eager:true}) as Record<string,string>).map(([path,xml])=>({id:path.split("/").pop()!.replace(".bpmn",""),xml}));
const templateNames:Record<string,string>={SDD_Overview:"Весь процесс SDD",SDD_Requirements:"Подготовка ТЗ",SDD_Decomposition:"Декомпозиция",SDD_Design:"Проектирование",SDD_Implementation:"Разработка и PR",SDD_Release:"Подготовка выпуска",SDD_Support:"Вспомогательные процессы"};
type Block={label:string;type:string;kind?:Kind;icon:string;eventDefinitionType?:string};
const blocks:Block[]=[
 {label:"Начало",type:"bpmn:StartEvent",icon:"○"},
 {label:"Человек",type:"bpmn:UserTask",kind:"HUMAN",icon:"♙"},
 {label:"Агент",type:"bpmn:ServiceTask",kind:"AGENT",icon:"◇"},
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
type Draft={id:string;name:string;xml:string;templateId:string|null;updatedAt:string};
type Issue={id:string;message:string};
const emptyId=()=>crypto.randomUUID();
function message(error:unknown){return error instanceof Error?error.message:"Не удалось выполнить действие.";}
function exportFile(xml:string,name:string){const url=URL.createObjectURL(new Blob([xml],{type:"application/xml;charset=utf-8"}));const a=document.createElement("a");a.href=url;a.download=filename(name);a.click();setTimeout(()=>URL.revokeObjectURL(url),2000);}
function translate(str:string,replacements?:Record<string,string>){const dictionary:Record<string,string>={"Create start event":"Начальное событие","Create end event":"Конечное событие","Create gateway":"Развилка","Create task":"Задание","Create expanded sub-process":"Подпроцесс","Create pool/participant":"Пул / участник","Create data object reference":"Объект данных","Activate hand tool":"Перемещение холста","Activate lasso tool":"Выделение","Activate create/remove space tool":"Раздвинуть элементы","Activate global connect tool":"Соединить элементы","Append task":"Добавить задание","Append end event":"Добавить конец","Append gateway":"Добавить развилку","Remove":"Удалить","Change element":"Изменить тип","Connect using sequence/message flow or association":"Соединить"};return (dictionary[str]??str).replace(/\{([^}]+)\}/g,(_,key:string)=>replacements?.[key]??"{"+key+"}");}
function readLocal():Draft[]{try{const v:unknown=JSON.parse(localStorage.getItem(storageKey("index"))??"[]");return Array.isArray(v)?v.filter(x=>x&&typeof x.id==="string"&&typeof x.name==="string"&&typeof x.xml==="string"&&typeof x.updatedAt==="string").slice(0,20):[];}catch{return [];}}
export default function ProcessDesigner({preview=true}:{preview?:boolean}){
 const host=useRef<HTMLDivElement>(null),file=useRef<HTMLInputElement>(null),model=useRef<Modeler|null>(null);
 const [selected,setSelected]=useState<Element|null>(null),[tick,refresh]=useState(0),[ready,setReady]=useState(false),[busy,setBusy]=useState(false);
 const [error,setError]=useState(""),[notice,setNotice]=useState(""),[issues,setIssues]=useState<Issue[]>([]),[advanced,setAdvanced]=useState(false);
 const [draft,setDraft]=useState<{id:string;name:string;templateId:string|null}>({id:emptyId(),name:"Новый процесс",templateId:null});
 const [saved,setSaved]=useState<Draft[]>(readLocal),[template,setTemplate]=useState("SDD_Requirements");
 const [dirty,setDirty]=useState(false);
 const dirtyRef=useRef(false),importing=useRef(false),saveTimer=useRef<ReturnType<typeof setTimeout>|null>(null),alive=useRef(true),generation=useRef(0),savedGeneration=useRef(-1);
 const current=useRef(draft);current.current=draft;
 const updateDirty=(v:boolean)=>{if(v)generation.current++;dirtyRef.current=v;setDirty(v);};
 async function xmlOf(m:Modeler){const result=await m.saveXML({format:true});if(!result.xml)throw Error("Схема не сохранена.");return nonExecutableXml(result.xml);}
 function persist(row:Draft){const list=readLocal().filter(x=>x.id!==row.id);const next=[row,...list];if(next.length>20)throw Error("Лимит 20 учебных черновиков. Экспортируйте и удалите лишний.");localStorage.setItem(storageKey("index"),JSON.stringify(next));setSaved(next);}
 async function saveDraft(){const m=model.current;if(!m||importing.current)return;const d={...current.current},revision=generation.current;try{const xml=await xmlOf(m);if(!alive.current||current.current.id!==d.id||importing.current||revision<savedGeneration.current)return;persist({...d,xml,updatedAt:new Date().toISOString()});savedGeneration.current=revision;if(generation.current===revision)updateDirty(false);setNotice("Черновик сохранён в этом браузере.");}catch(e){if(alive.current)setError(message(e));}}
 const saveRef=useRef(saveDraft);saveRef.current=saveDraft;
 function schedule(){if(saveTimer.current)clearTimeout(saveTimer.current);saveTimer.current=setTimeout(()=>void saveRef.current(),850);}
 useEffect(()=>{
  if(!host.current)return;alive.current=true;
  const m=new Modeler({container:host.current,moddleExtensions:{sdd:moddle},additionalModules:[{translate:["value",translate]}]});
  model.current=m;importing.current=true;
  m.on("selection.changed",(event:unknown)=>{const a=(event as {newSelection?:Element[]}).newSelection??[];setSelected(a.length===1?(a[0].labelTarget??a[0]):null);});
  m.on("commandStack.changed",()=>{refresh(x=>x+1);if(!importing.current){updateDirty(true);setIssues([]);schedule();}});
  void m.createDiagram().then(()=>{if(!alive.current)return;service(m,"canvas").zoom("fit-viewport");setReady(true);}).catch(e=>{if(alive.current)setError(message(e));}).finally(()=>{importing.current=false;});
  const ro=new ResizeObserver(()=>{if(alive.current)service(m,"canvas").resized();});ro.observe(host.current);
  const unload=(event:BeforeUnloadEvent)=>{if(dirtyRef.current){event.preventDefault();event.returnValue="";}};
  window.addEventListener("beforeunload",unload);
  return()=>{alive.current=false;ro.disconnect();window.removeEventListener("beforeunload",unload);if(saveTimer.current)clearTimeout(saveTimer.current);m.destroy();model.current=null;};
 },[]);
 async function open(xml:string|undefined,next:{id:string;name:string;templateId:string|null}){
  const m=model.current;if(!m||busy)return;
  if(dirtyRef.current&&!window.confirm("Открыть другую схему? Несохранённые изменения могут быть потеряны."))return;
  if(saveTimer.current)clearTimeout(saveTimer.current);
  setBusy(true);setError("");setNotice("");setIssues([]);importing.current=true;
  let previous:string|undefined;
  try {
   if(xml)checkXmlText(xml);previous=await xmlOf(m);
   if(xml)await m.importXML(nonExecutableXml(xml));else await m.createDiagram();
   current.current=next;savedGeneration.current=-1;setDraft(next);setSelected(null);service(m,"canvas").zoom("fit-viewport");setReady(true);updateDirty(true);
  }catch(e){setError(message(e));if(previous)try{await m.importXML(previous);service(m,"canvas").zoom("fit-viewport");}catch{setReady(false);}}
  finally{importing.current=false;setBusy(false);if(dirtyRef.current)schedule();}
 }
 function changeName(name:string){const next={...current.current,name};current.current=next;setDraft(next);updateDirty(true);schedule();}
 function execute(fn:(m:Modeler)=>void){const m=model.current;if(!m||!ready||busy)return;try{setError("");fn(m);refresh(x=>x+1);}catch(e){setError(message(e));}}
 function shape(m:Modeler,b:Block){const factory=service(m,"elementFactory");const e=b.type==="bpmn:Participant"?factory.createParticipantShape():factory.createShape({type:b.type,...(b.type==="bpmn:SubProcess"?{isExpanded:false}:{}),...(b.eventDefinitionType?{eventDefinitionType:b.eventDefinitionType}:{})});if(b.kind){for(const [key,value] of Object.entries(defaults(b.kind)))e.businessObject.set("sdd:"+key,value);e.businessObject.set("name",b.label);}return e;}
 function place(event:ReactMouseEvent|ReactDragEvent,b:Block){execute(m=>service(m,"create").start(event.nativeEvent,shape(m,b)));}
 function append(b:Block){execute(m=>{if(!selected||!canAppend)return;const e=service(m,"autoPlace").append(selected,shape(m,b));service(m,"selection").select(e);setSelected(e);});}
 const canAppend=!!selected&&(/Task$|Event$|Gateway$|SubProcess$|CallActivity$/.test(selected.type))&&selected.type!=="bpmn:EndEvent";
 function update(props:Record<string,unknown>){execute(m=>{if(selected)service(m,"modeling").updateProperties(selected,props);});}
 function attr(key:keyof TaskAttributes,value:string){update({["sdd:"+key]:value});}
 function applyQuickCondition(preset:string){
  if(!preset)return;
  const [field,value]=preset.split(":");
  const labels:Record<string,string>={APPROVE:"Принять",REWORK:"На доработку",REJECT:"Отказ",PASS:"Успех",FAIL:"Ошибка"};
  update({"sdd:condition":JSON.stringify({field,operator:"eq",value}),name:labels[value]??value});
 }
 function changeKind(kind:Kind){execute(m=>{
  if(!selected||!isTask(selected))return;
  const attrs=Object.fromEntries(attributeKeys.map(k=>[k,text(selected.businessObject,"sdd:"+k)])) as TaskAttributes;
  const target=kind==="HUMAN"?"bpmn:UserTask":"bpmn:ServiceTask";
  const e=selected.type===target?selected:service(m,"bpmnReplace").replaceElement(selected,{type:target});
  const prior=getOperation(attrs.operationKey);
  const compatible=!!prior&&prior.kinds.includes(kind);
  const next={...attrs,executorKind:kind,operationKey:compatible?attrs.operationKey:defaults(kind).operationKey,operationRevision:"1",settings:compatible?attrs.settings:"{}"};
  service(m,"modeling").updateProperties(e,Object.fromEntries(Object.entries(next).map(([k,v])=>["sdd:"+k,v])));
  service(m,"selection").select(e);setSelected(e);
 });}
 function setOperation(key:string){update({"sdd:operationKey":key,"sdd:operationRevision":"1","sdd:settings":"{}"});}
 async function importFile(event:ChangeEvent<HTMLInputElement>){const picked=event.target.files?.[0];event.target.value="";if(!picked)return;try{if(picked.size>240000)throw Error("Файл слишком большой.");await open(await picked.text(),{id:emptyId(),name:picked.name.replace(/\.bpmn$|\.xml$/i,""),templateId:null});}catch(e){setError(message(e));}}
 async function exportDiagram(){const m=model.current;if(!m)return;try{exportFile(await xmlOf(m),draft.name);}catch(e){setError(message(e));}}
 function validate(){execute(m=>{
  const all=service(m,"elementRegistry").getAll().filter(e=>!e.labelTarget);
  const result:Issue[]=[];
  if(!all.some(e=>e.type==="bpmn:StartEvent"))result.push({id:"",message:"Добавьте начало процесса."});
  if(!all.some(e=>e.type==="bpmn:EndEvent"))result.push({id:"",message:"Добавьте завершение процесса."});
  for(const e of all){
   const b=e.businessObject;
   if(isTask(e)){for(const issue of taskIssues(text(b,"sdd:executorKind"),text(b,"sdd:roleKey"),text(b,"sdd:operationKey"),text(b,"sdd:inputMappings"),text(b,"sdd:outputName")))result.push({id:e.id,message:(b.name||e.id)+": "+issue});}
   if(e.type==="bpmn:ExclusiveGateway"&&(e.outgoing??[]).length>1){for(const edge of e.outgoing??[]){if(b.default?.id===edge.id)continue;try{const c=readCondition(text(edge.businessObject,"sdd:condition"));if(!c||!c.field.trim()||(c.operator!=="exists"&&!c.value.trim()))throw Error();}catch{result.push({id:edge.id,message:"Укажите условие ветки: "+(edge.businessObject.name||edge.id)});}}}
  }
  setIssues(result);setNotice(result.length?"Найдены замечания к черновику.":"Локальная проверка черновика пройдена. Публикация и исполнение не подключены.");
 });}
 function focus(id:string){execute(m=>{const e=service(m,"elementRegistry").get(id);if(e){service(m,"canvas").scrollToElement(e);service(m,"selection").select(e);}});}
 function removeLocal(id:string){if(id===current.current.id&&dirtyRef.current){setError("Сначала сохраните или откройте другой черновик.");return;}if(!window.confirm("Удалить сохранённый учебный черновик?"))return;try{const next=readLocal().filter(x=>x.id!==id);localStorage.setItem(storageKey("index"),JSON.stringify(next));setSaved(next);}catch(e){setError(message(e));}}
 const bo=selected?.businessObject;
 const kind=selected&&isTask(selected)?kindOf(selected):null;
 const operation=bo&&kind?getOperation(text(bo,"sdd:operationKey")):undefined;
 let mappings:Mapping[]=[];let condition:Condition|null=null;let settings:Record<string,unknown>={};let malformed=false;
 if(bo)try{mappings=readMappings(text(bo,"sdd:inputMappings"));condition=readCondition(text(bo,"sdd:condition"));const raw=text(bo,"sdd:settings");if(raw){const parsed=JSON.parse(raw);if(!parsed||Array.isArray(parsed)||typeof parsed!=="object")throw Error();settings=parsed;}}catch{malformed=true;}
 const engine=model.current;
 return <section className="sdd-modeler" data-revision={tick}>
  <header className="bpmn-heading"><div><span className="eyebrow">BPMN 2.0 · учебный редактор</span><h1>Процессы</h1><p>Создавайте схему из шаблона, меняйте исполнителей и связи.</p></div><div className="bpmn-actions"><button disabled={busy||!ready} onClick={()=>void open(undefined,{id:emptyId(),name:"Новый процесс",templateId:null})}>+ Новый</button><button disabled={busy||!ready} onClick={()=>file.current?.click()}>Импорт BPMN</button><input ref={file} type="file" accept=".bpmn,.xml,application/xml" hidden onChange={importFile}/></div></header>
  {preview&&<p className="notice">Предпросмотр M1: только синтетические черновики в этом браузере. Команды Kaneo, серверное хранение, публикация и исполнение пока не подключены. Не вводите секреты или реальные рабочие данные. Ни один агент не запускается.</p>}
  <div className="bpmn-library"><label>Шаблон<select value={template} onChange={e=>setTemplate(e.target.value)}>{templates.map(t=><option key={t.id} value={t.id}>{templateNames[t.id]??t.id}</option>)}</select></label><button disabled={busy||!ready} onClick={()=>{const t=templates.find(x=>x.id===template);if(t)void open(t.xml,{id:emptyId(),name:templateNames[t.id]??t.id,templateId:t.id});}}>Создать из шаблона</button><label>Черновики<select value="" onChange={e=>{const d=saved.find(x=>x.id===e.target.value);if(d)void open(d.xml,{id:d.id,name:d.name,templateId:d.templateId});}}><option value="">Открыть сохранённый…</option>{saved.map(d=><option key={d.id} value={d.id}>{d.name} · {d.updatedAt.slice(0,16).replace("T"," ")}</option>)}</select></label>{saved.some(d=>d.id===draft.id)&&<button onClick={()=>removeLocal(draft.id)}>Удалить сохранённый</button>}</div>
  <div className="bpmn-toolbar">
   <input aria-label="Название процесса" disabled={busy} value={draft.name} maxLength={150} onChange={e=>changeName(e.target.value)}/>
   <button title="Отменить" disabled={!ready||busy||!engine||!service(engine,"commandStack").canUndo()} onClick={()=>execute(m=>service(m,"commandStack").undo())}>↶</button>
   <button title="Повторить" disabled={!ready||busy||!engine||!service(engine,"commandStack").canRedo()} onClick={()=>execute(m=>service(m,"commandStack").redo())}>↷</button>
   <button title="Уменьшить" onClick={()=>execute(m=>{const c=service(m,"canvas");c.zoom(Math.max(.2,c.zoom()/1.2));})}>−</button>
   <button title="Вписать схему" onClick={()=>execute(m=>{service(m,"canvas").zoom("fit-viewport");})}>Вписать</button>
   <button title="Увеличить" onClick={()=>execute(m=>{const c=service(m,"canvas");c.zoom(Math.min(3,c.zoom()*1.2));})}>+</button>
   <button disabled={!ready||busy} onClick={validate}>Проверить</button>
   <button disabled={!ready||busy} onClick={()=>void saveDraft()}>Сохранить</button>
   <button className="primary" disabled={!ready||busy} onClick={()=>void exportDiagram()}>Экспорт BPMN</button>
  </div>
  <datalist id="bpmn-input-sources">{Array.from(new Set(["story","task","context","feedback","previousRevision",...(ready&&engine?service(engine,"elementRegistry").getAll().filter(x=>isTask(x)).flatMap(x=>[text(x.businessObject,"sdd:outputName"),...((getOperation(text(x.businessObject,"sdd:operationKey"))?.outputs??[]).map(port=>x.id+"."+port))]).filter(Boolean):[])])).map(value=><option key={value} value={value}/>)}</datalist>
  <div className="bpmn-editor">
   <aside className="bpmn-palette"><strong>Элементы</strong><small>Потяните на схему или нажмите и разместите.</small>{[...blocks,...(advanced?extraBlocks:[])].map((b,i)=><button key={i} draggable disabled={!ready||busy} onDragStart={e=>place(e,b)} onClick={e=>place(e,b)}><span aria-hidden>{b.icon}</span>{b.label}</button>)}<button disabled={!ready||busy} onClick={e=>execute(m=>service(m,"globalConnect").start(e.nativeEvent))}>↗ Соединить</button><label className="bpmn-switch"><input type="checkbox" checked={advanced} onChange={e=>setAdvanced(e.target.checked)}/> Все элементы BPMN</label><small>Контекстные значки у блока: связи, тип, удаление. Дорожки — через пул и контекстную панель.</small></aside>
   <div className={"bpmn-canvas-wrap "+(advanced?"show-native":"")}><div ref={host} className="bpmn-canvas" aria-label="Редактор BPMN"/>{!ready&&<p className="bpmn-loading">Подготовка редактора…</p>}</div>
   <aside className="bpmn-properties">
    <strong>Свойства</strong>{!selected||!bo?<p className="muted">Выберите элемент на схеме.</p>:<>
     <label>Название<input value={bo.name??""} maxLength={200} onChange={e=>update({name:e.target.value})}/></label>
     <small className="muted">{selected.type.replace("bpmn:","")}</small>
     {canAppend&&<><label>Следующий шаг<select value="" onChange={e=>{const b=blocks[Number(e.target.value)];if(b)append(b);}}><option value="">+ Добавить со стрелкой</option>{blocks.map((b,i)=>b.type==="bpmn:StartEvent"||b.type==="bpmn:DataObjectReference"?null:<option key={i} value={i}>{b.label}</option>)}</select></label></>}
     {kind&&<>
      <label>Исполнитель<select value={kind} onChange={e=>changeKind(e.target.value as Kind)}><option value="HUMAN">Человек</option><option value="AGENT">Агент</option><option value="SERVICE">Автоматическая операция</option></select></label>
      <label>Роль<select value={text(bo,"sdd:roleKey")} onChange={e=>attr("roleKey",e.target.value)}><option value="">Выбрать роль</option>{supportedRoles(kind).map(([id,label])=><option key={id} value={id}>{label}</option>)}</select></label>
      <label>Действие<select value={text(bo,"sdd:operationKey")} onChange={e=>setOperation(e.target.value)}><option value="">Выбрать действие</option>{Array.from(new Set(catalog.filter(o=>o.kinds.includes(kind)).map(o=>o.provider))).map(provider=><optgroup key={provider} label={provider}>{catalog.filter(o=>o.provider===provider&&o.kinds.includes(kind)).map(o=><option key={o.key} value={o.key}>{o.title}</option>)}</optgroup>)}</select></label>
      <label>Задание / описание<textarea rows={3} maxLength={3000} value={text(bo,"sdd:instruction")} onChange={e=>attr("instruction",e.target.value)}/></label>
      {operation&&<><small className="muted">Каталог v{operation.version} · {operation.availability==="EXISTING_COMPONENT"?"Сервис существует; BPMN-адаптер не подключён":"Интеграция запланирована"}</small>
      {operation.inputs.map(port=><label key={port}>Вход: {port}<input list="bpmn-input-sources" placeholder="Имя результата / источник" maxLength={200} value={mappings.find(x=>x.port===port)?.source??""} onChange={e=>{const value=e.target.value;attr("inputMappings",JSON.stringify([...mappings.filter(x=>x.port!==port),...(value?[{port,source:value}]:[])]));}}/></label>)}</>}
      <label>Результат<input value={text(bo,"sdd:outputName")} maxLength={200} onChange={e=>attr("outputName",e.target.value)}/></label>
      {operation&&<details><summary>Выходные данные</summary>{operation.outputs.map(port=><p className="tiny mono" key={port}>{selected.id}.{port}</p>)}<small>Технические ссылки формируются автоматически. Для импортированных схем может быть задано отдельное сопоставление выходов.</small></details>}
      <details><summary>Дополнительные настройки</summary>
      <label>Связь с задачей Kaneo<select value={text(bo,"sdd:taskBinding")} onChange={e=>attr("taskBinding",e.target.value)}><option value="">Не настроено</option><option value="EXISTING">Текущая задача</option><option value="CREATE_CHILD">Новая связанная задача</option>{kind==="SERVICE"&&<option value="NONE_TECHNICAL">Техническое действие</option>}</select></label>
      <label>Подключение (логическое имя)<input maxLength={128} value={text(bo,"sdd:connectionRef")} onChange={e=>attr("connectionRef",e.target.value)}/></label>
      {operation?.fields.map(f=><label key={f.key}>{f.label}<input maxLength={200} value={String(settings[f.key]??"")} onChange={e=>attr("settings",JSON.stringify({...settings,[f.key]:e.target.value}))}/></label>)}
      </details>
     </>}
     {selected.type==="bpmn:CallActivity"&&<>
      <label>Шаблон подпроцесса<select value={text(bo,"calledElement")} onChange={e=>update({calledElement:e.target.value})}><option value="">Не выбран</option>{templates.map(t=><option key={t.id} value={t.id}>{templateNames[t.id]??t.id}</option>)}</select></label>
      <button disabled={!templates.some(t=>t.id===text(bo,"calledElement"))} onClick={async()=>{const t=templates.find(t=>t.id===text(bo,"calledElement"));if(t){await saveDraft();void open(t.xml,{id:emptyId(),name:templateNames[t.id]??t.id,templateId:t.id});}}}>Открыть копию шаблона подпроцесса</button>
      <small>Связь с опубликованной командной редакцией появится на M2/M3.</small>
     </>}
     {selected.type==="bpmn:SequenceFlow"&&<><strong>Условие перехода</strong><label>Быстрое условие<select value="" onChange={e=>applyQuickCondition(e.target.value)}><option value="">Выбрать типовое…</option><option value="decision:APPROVE">Решение: принять</option><option value="decision:REWORK">Решение: на доработку</option><option value="decision:REJECT">Решение: отказ</option><option value="verdict:PASS">Проверка успешна</option><option value="verdict:FAIL">Проверка не прошла</option></select></label><datalist id="bpmn-condition-fields">{["decision","verdict","outcome",...catalog.flatMap(o=>o.outputs)].filter((v,i,a)=>a.indexOf(v)===i).map(v=><option key={v} value={v}/>)}</datalist><label>Поле результата<input list="bpmn-condition-fields" value={condition?.field??""} placeholder="decision / verdict" onChange={e=>update({"sdd:condition":JSON.stringify({...condition,field:e.target.value,operator:condition?.operator??"eq",value:condition?.value??""})})}/></label><label>Сравнение<select value={condition?.operator??"eq"} onChange={e=>update({"sdd:condition":JSON.stringify({field:condition?.field??"",operator:e.target.value,value:condition?.value??""})})}><option value="eq">Равно</option><option value="neq">Не равно</option><option value="exists">Есть значение</option></select></label><label>Значение<input value={condition?.value??""} onChange={e=>update({"sdd:condition":JSON.stringify({field:condition?.field??"",operator:condition?.operator??"eq",value:e.target.value})})}/></label>{selected.source?.type==="bpmn:ExclusiveGateway"&&<label className="bpmn-switch"><input type="checkbox" checked={selected.source.businessObject.default?.id===selected.id} onChange={e=>execute(m=>service(m,"modeling").updateProperties(selected.source!,{default:e.target.checked?bo:undefined}))}/> Ветка по умолчанию</label>}</>}
     {malformed&&<p className="notice error">Некорректные расширенные свойства импортированной схемы.</p>}
     <button onClick={()=>execute(m=>service(m,"modeling").removeElements([selected]))}>Удалить элемент</button>
    </>}
   </aside>
  </div>
  <footer className="bpmn-foot"><span>{busy?"Загрузка…":dirty?"Есть изменения":"Готово"} · {notice}</span><span>Публикация недоступна на M1</span></footer>
  {error&&<p className="notice error" role="alert">{error}</p>}
  {issues.length>0&&<section className="panel"><h3>Замечания ({issues.length})</h3>{issues.map((i,n)=><div key={n} className="bpmn-issue"><span>{i.message}</span>{i.id&&<button onClick={()=>focus(i.id)}>Показать</button>}</div>)}</section>}
 </section>;
}
