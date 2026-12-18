import {diagramDelta} from "./runtime-api";
import type {AuthoringConnection} from "./authoring-api";
import {ApiFailure,errorText} from "../api";
import {expandPage,includeSelected,insertShape} from "./diagrams";
import {ruleDiagram} from "./rule-diagram";
import {finiteRule} from "./formal";
import {spec,statement,type Spec} from "./model";
import {useEffect,useRef,useState} from "react";
import Modeler from "bpmn-js/lib/Modeler";
import "bpmn-js/dist/assets/diagram-js.css";
import "bpmn-js/dist/assets/bpmn-js.css";
import "bpmn-js/dist/assets/bpmn-font/css/bpmn.css";
import {createPortal} from "react-dom";
import {diagramMode,modes,normalize,origin,pack,proposal,seed,unpack,type Mode} from "./diagrams";
import {save} from "./model";
import type {Frame,Note,Patch,Vertex} from "./product-network";
import "./diagram-studio.css";

type Props={connection:AuthoringConnection;id:string;f:Frame;edit:boolean;submit:(p:Patch)=>void};
type Source={rule?:Spec;key?:string;mode:Mode;old?:Vertex;body?:string;name?:string};
type Exporter=()=>Promise<string>;
const titles={BPMN:"Бизнес-процесс",C4:"Архитектура",ER:"Модель данных"};
const errors:Record<string,string>={
 version:"Изменилась версия проекта. Скачайте рисунок перед обновлением страницы.",
 binding:"Привязка устарела, отсутствует в проекте или относится к другому типу. Проверьте связи и версию.",
 refresh:"Модель изменилась. Сначала обновите схему из модели.",
 duplicate:"Повторяется ID, объект или связь. Для копии фигуры удалите sddKey и sddLinks.",
 component:"Укажите четыре строки — название, [Component], система · ответственность, граница.",
 field:"Строка внутри сущности должна иметь вид PK id : integer или amount : number ∗.",
 regroup:"Поля изменили сущность. Используйте «Перестроить» после скачивания текущей раскладки.",
 empty:"Нет привязанных объектов. Добавьте компонент или поле по образцу из раздела «Связи».",
 page:"Для синхронизации нужна одна страница draw.io.",
 scope:"Нужен один плоский процесс BPMN без пулов и вложенных процессов. Проверьте ссылки и дополнительные элементы.",
 process:"Проверьте типы шагов, уникальность ID и названия в процессе.",
 flow:"Проверьте начало и конец каждого перехода.",
 missing:"Для первой привязки выберите бизнес-процесс в «Связях» или отправьте новую схему на согласование.",
 layout:"Не найдены координаты шагов BPMN.",size:"Разделите схему на части до 100 объектов и 240 КБ."
};
const message=(e:unknown)=>e instanceof ApiFailure?errors[e.code.replace(/^diagram-/,"")]??errorText(e):e instanceof Error?e.message:"Не удалось открыть схему.";
type CanvasProps={mode:Mode;xml:string;ready:(fn:Exporter)=>void;error:(s:string)=>void;dirty:()=>void};

function Process({xml,ready,error,dirty}:CanvasProps){
 const host=useRef<HTMLDivElement>(null);
 useEffect(()=>{
  let active=true;
  const m=new Modeler({container:host.current!});
  (async()=>{
   if(xml)await m.importXML(xml);else await m.createDiagram();
   if(!active)return;
   m.get<{zoom:(z:string)=>void}>("canvas").zoom("fit-viewport");
   m.on("commandStack.changed",dirty);
   ready(async()=>normalize("BPMN",(await m.saveXML({format:true})).xml??""));
  })().catch(e=>{if(active)error(message(e));});
  return ()=>{active=false;m.destroy();};
 },[xml]);
 return <div className="ds-canvas" ref={host}/>;
}

function Draw({mode,xml,ready,error,dirty}:CanvasProps){
 const frame=useRef<HTMLIFrameElement>(null);
 useEffect(()=>{
  const iframe=frame.current!;
  let pending:((xml:string)=>void)|undefined,alarm:number,loaded=false;
  const send=(data:object)=>iframe.contentWindow?.postMessage(JSON.stringify(data),origin);
  const timeout=window.setTimeout(()=>error("Редактор не ответил. Проверьте архив draw.io и локальный порт 5182."),15000);
  function receive(e:MessageEvent){
   if(e.origin!==origin||e.source!==iframe.contentWindow||typeof e.data!=="string")return;
   let event;
   try{event=JSON.parse(e.data);}catch{return;}
   if(event?.event==="configure")send({action:"configure",config:{defaultLibraries:(mode==="C4"?"c4":"er")+";general",enableCustomLibraries:false}});
   if(event?.event==="init")send({action:"load",xml,autosave:1,title:titles[mode]});
   if(event?.event==="load"&&!loaded){
    loaded=true;clearTimeout(timeout);
    send({action:"fit",maxScale:1,border:28});
    ready(()=>new Promise((resolve,reject)=>{
     pending=resolve;
     alarm=window.setTimeout(()=>{pending=undefined;reject(Error("Время выгрузки истекло. Повторите сохранение."));},8000);
     send({action:"export",format:"xml",uncompressed:true});
    }));
   }
   if(event?.event==="autosave")dirty();
   if(event?.event==="export"&&pending&&typeof event.xml==="string"){
    clearTimeout(alarm);pending(event.xml);pending=undefined;
   }
  }
  window.addEventListener("message",receive);
  iframe.src=origin+"/?embed=1&proto=json&configure=1&lang=ru&offline=1&pwa=0&stealth=1&plugins=0&noExitBtn=1&noSaveBtn=1&spin=1&libs="+(mode==="C4"?"c4":"er")+";general";
  return ()=>{window.removeEventListener("message",receive);clearTimeout(timeout);clearTimeout(alarm);};
 },[mode,xml]);
 return <iframe ref={frame} title={"draw.io "+mode} sandbox="allow-scripts allow-same-origin allow-modals allow-downloads" referrerPolicy="no-referrer"/>;
}

function Studio({connection,id,f,edit,submit,source,close}:{source:Source;close:()=>void}&Partial<Props>){
 const {mode,old,body,name}=source;
 const [diagramId]=useState(()=>old?.id??mode+"-"+crypto.randomUUID());
 const [adding,add]=useState(false);
 const [share,setShare]=useState(false),[refreshed,refresh]=useState(false);
 const processes=f?.nodes.filter(n=>n.kind==="PROCESS"&&!f.stale[n.key])??[];
 const [processKey,selectProcess]=useState(()=>processes.find(n=>old?.links.some(e=>e.target===n.key))?.key??"");
 const [title,rename]=useState(name??old?.title??titles[mode]);
 const [xml,load]=useState<string>(),[error,fail]=useState(""),[busy,wait]=useState(false),[changed,change]=useState(false);
 const [keys,link]=useState<string[]>([]),[visible,show]=useState(false),[term,search]=useState("");
 const [exporter,set]=useState<Exporter>(),[serial,restart]=useState(0);
 const dialog=useRef<HTMLDialogElement>(null);
 useEffect(()=>{
  const node=dialog.current!;node.showModal();
  let active=true;
  const saved=body??old?.body;
  if(source.rule){
   try{load(ruleDiagram(title,source.rule));link(source.key?[source.key]:[]);}catch(e){fail(message(e));}
  }else if(saved){
   link(old?.links.map(e=>e.target)??[]);
   unpack(saved).then(text=>{if(active)load(normalize(mode,text));}).catch(e=>fail(message(e)));
  }else if(f){
   const initial=seed(mode,f);
   link(initial.keys);load(initial.xml);
  }
  return ()=>{active=false;node.close();};
 },[]);
 useEffect(()=>{
  if(!changed)return;
  const warn=(e:BeforeUnloadEvent)=>{e.preventDefault();e.returnValue=true;};
  window.addEventListener("beforeunload",warn);
  return ()=>window.removeEventListener("beforeunload",warn);
 },[changed]);
 function cancel(){if(!busy&&(!changed||confirm("Закрыть без сохранения изменений?")))close();}
 async function run(fn:()=>Promise<void>){
  wait(true);fail("");
  try{await fn();}catch(e){fail(message(e));}finally{wait(false);}
 }
 function replace(value:string,refs:string[]){
  if(changed&&!confirm("Заменить текущий рисунок?"))return;
  refresh(false);set(undefined);load(value);link(refs);restart(v=>v+1);change(true);
 }
 async function sync(direction:"PUSH"|"PULL"){
  if(!connection||!id||!f||!submit||!exporter)return;
  const raw=normalize(mode,await exporter());
  let xml=mode==="BPMN"?raw:await expandPage(raw);
  if(mode!=="BPMN"&&direction==="PULL")xml=includeSelected(xml,mode,f,keys);
  if(mode==="BPMN"&&direction==="PUSH"&&processKey&&!refreshed&&!old?.links.some(e=>e.target===processKey))
   throw Error("Сначала обновите схему из выбранного бизнес-процесса.");
  const delta=await diagramDelta(connection,id,{head:f.head,project:f.project,mode,xml,direction,diagramId,title,share,refreshed,
   processKey:mode==="BPMN"?processKey:undefined});
  const refs=[...new Set([...keys,...delta.keys])];
  const info=delta.warnings.join("\n");
  if(direction==="PULL"){
   if(!confirm([info,"Обновить связанные фигуры и стрелки из модели? Несохранённые изменения этих полей будут заменены."].filter(Boolean).join("\n")))return;
   const next=normalize(mode,delta.xml);
   if(mode==="BPMN"&&processKey)rename(processes.find(n=>n.key===processKey)!.title);
   set(undefined);load(next);link(refs);restart(v=>v+1);change(true);refresh(true);
  }else{
   const patch=proposal(f,mode,title,await pack(mode,normalize(mode,delta.xml)),refs,old,delta.notes,diagramId);
   if(confirm([info,"Изменений объектов модели · "+delta.notes.length+". Перейти к просмотру пакета? Удаление фигуры не удаляет объект модели."].filter(Boolean).join("\n")))submit(patch);
  }
 }
 const ext=mode==="BPMN"?".bpmn":".drawio";
 const Canvas=mode==="BPMN"?Process:Draw;
 return createPortal(<dialog ref={dialog} className="ds" aria-label={titles[mode]} onCancel={e=>{e.preventDefault();cancel();}}>
  <div className="ds-bar">
   <strong>{mode}</strong>
   <input aria-label="Название схемы" maxLength={200} value={title} readOnly={!edit} onChange={e=>{rename(e.target.value);change(true);}}/>
   {edit&&f&&<>
    {mode!=="BPMN"&&<button disabled={busy||!exporter} onClick={()=>add(!adding)}>{mode==="C4"?"+ Компонент":"+ Поле"}</button>}
    <button onClick={()=>show(!visible)}>Связи · {keys.length}</button>
    {mode!=="BPMN"&&<button disabled={busy} onClick={()=>{
     if(old&&!changed&&!confirm("Перестроить рисунок по текущей модели? Ручная раскладка не сохранится."))return;
     const next=seed(mode,f);replace(next.xml,next.keys);
    }}>Перестроить</button>}
    <button disabled={busy||!exporter} onClick={()=>void run(()=>sync("PULL"))}>Обновить из модели</button>
    <button className="primary" disabled={busy||!exporter} onClick={()=>void run(()=>sync("PUSH"))}>Сверить и согласовать</button>
    <label className="ds-file">Импорт<input type="file" disabled={busy} accept={ext+",.xml"} onChange={e=>{
     const file=e.target.files?.[0];e.target.value="";
     if(file)void run(async()=>{
      if(file.size>240000)throw Error("Файл превышает 240 КБ.");
      replace(normalize(mode,await file.text()),[]);
     });
    }}/></label>
   </>}
   <button disabled={busy||!exporter} onClick={()=>void run(async()=>{
    save(normalize(mode,await exporter!()),title.replace(/[^\p{L}\p{N}_.-]+/gu,"-")+ext);
   })}>Скачать {ext}</button>
   {edit&&submit&&f&&<button disabled={!exporter||busy} onClick={()=>void run(async()=>{
    const raw=normalize(mode,await exporter!());
    submit(proposal(f,mode,title,await pack(mode,raw),keys,old));
   })}>Только рисунок</button>}
   <button disabled={busy} onClick={cancel}>Закрыть</button>
  </div>
  {adding&&mode!=="BPMN"&&<form className="ds-bar" onSubmit={e=>{
   e.preventDefault();
   const values=new FormData(e.currentTarget);
   void run(async()=>{
    const next=insertShape(await expandPage(await exporter!()),mode,values);
    set(undefined);load(next);restart(v=>v+1);change(true);add(false);
   });
  }}>
   {mode==="C4"?<>
    <input required name="title" placeholder="Компонент" maxLength={200}/>
    <input required name="system" placeholder="Система" maxLength={480}/>
    <input required name="responsibility" placeholder="Ответственность" maxLength={480}/>
    <input required name="boundary" placeholder="Граница" maxLength={480}/>
   </>:<>
    <input required name="entity" placeholder="Сущность" maxLength={48}/>
    <input required name="field" placeholder="Поле" maxLength={48}/>
    <select name="type" aria-label="Тип поля">{["integer","number","string","boolean"].map(v=><option key={v}>{v}</option>)}</select>
    <label><input type="checkbox" name="key"/>Ключ</label>
    <label><input type="checkbox" name="required"/>Обязательное</label>
   </>}
   <button disabled={busy||!exporter}>Добавить на схему</button>
  </form>}
  {visible&&f&&<section className="ds-links">
   <p>Объекты на схеме связываются автоматически. Отметьте дополнительные материалы любых этапов. «Только рисунок» сохраняет вложение без правок модели.</p>
   <label><input type="checkbox" checked={share} onChange={e=>setShare(e.target.checked)}/>Открыть новые объекты агентам после согласования и подключения версии. Доступ к существующим объектам сохранится.</label>
   {mode==="BPMN"?<>
    <label>Бизнес-процесс <select value={processKey} onChange={e=>{
     const k=e.target.value;selectProcess(k);refresh(false);change(true);
     link(keys.filter(v=>v!==processKey));
     if(k)rename(processes.find(n=>n.key===k)!.title);
    }}><option value="">По ID схемы</option>{processes.map(n=><option key={n.key} value={n.key}>{n.title} · {n.id}</option>)}</select></label>
    <p>Выберите существующий процесс и нажмите «Обновить из модели». Синхронизируются шаги, типы, названия и переходы. Условия и расширения остаются в XML.</p>
   </>:<>
    <p>{mode==="C4"?"Компонент — четыре строки простого текста. Для новой фигуры отключите HTML в draw.io.":"Добавьте строку в таблицу сущности. Типы — integer, number, boolean, string. ∗ означает обязательное поле."}</p>
    <pre>{mode==="C4"?"Калькулятор\n[Component]\nAPI · Вычисление результата\nСервер":"PK id : integer\namount : number ∗"}</pre>
    <p>Для добавления существующих компонентов или полей отметьте их ниже и нажмите «Обновить из модели».</p>
    <p>Подпишите стрелку между компонентами или строками — uses, depends, implements, verifies, documents, decides, supersedes. Удаление ранее связанной стрелки меняет связь.</p>
   </>}
   <input aria-label="Фильтр связей" placeholder="Поиск по ID или названию" value={term} onChange={e=>search(e.target.value)}/>
   {f.nodes.filter(n=>n.key!==old?.key&&n.kind!=="FILE"&&(mode!=="BPMN"||n.kind!=="PROCESS")&&(n.title+" "+n.id).toLowerCase().includes(term.toLowerCase())).map(n=>
    <label key={n.key}><input type="checkbox" checked={keys.includes(n.key)} onChange={e=>{link(e.target.checked?[...keys,n.key]:keys.filter(k=>k!==n.key));change(true);}}/>{n.title} · {n.id}</label>)}
  </section>}
  <small>{!edit?"Просмотр · изменения в окне не сохраняются":mode==="BPMN"?"bpmn-js · схема продукта не запускает процесс команды":"draw.io · локально · пунктир показывает зависимости проекта"}{changed?" · есть изменения":""}</small>
  {error&&<p role="alert">{error}</p>}
  {xml!==undefined&&<Canvas key={serial} mode={mode} xml={xml} ready={fn=>{set(()=>fn);fail("");}} error={fail} dirty={()=>change(true)}/>}
 </dialog>,document.body);
}

export function DiagramPreview({n}:{n:Pick<Note,"body">}){
 const [open,show]=useState(false);
 const mode=diagramMode(n.body);
 return mode?<><button onClick={()=>show(true)}>Просмотреть {mode}</button>
  {open&&<Studio source={{mode,body:n.body}} close={()=>show(false)}/>}</>:null;
}
export function RulePreview({rule,title}:{rule:Spec;title:string}){
 const [open,show]=useState(false);
 return <><button type="button" onClick={()=>show(true)}>BPMN · {rule.initial?"один переход":"решение"}</button>
  {open&&<Studio source={{mode:"BPMN",rule,name:title}} close={()=>show(false)}/>}</>;
}
export function DiagramStudio(props:Props){
 const [source,open]=useState<Source>();
 const list=props.f.nodes.filter(n=>n.kind==="NOTE"&&diagramMode(n.body));
 return <section className="ds-home">
  <strong>Схемы продукта</strong>
  <div className="pn-tools">{modes.map(mode=><button key={mode} onClick={()=>open({mode})}>{mode} · {titles[mode]}</button>)}</div>
  {props.f.nodes.map(n=>{
   if(props.f.stale[n.key]||n.key.length>100)return null;
   const candidate=n.kind==="CRITERION"?finiteRule(statement(n)):n;
   const rule=candidate&&spec(candidate);
   if(!rule)return null;
   return <div key={n.key}><button type="button" onClick={()=>open({mode:"BPMN",rule,key:n.key,name:n.title})}>
    BPMN · {n.title} · из модели v{n.version}</button></div>;
  })}
  {list.map(n=><div key={n.key}><button onClick={()=>open({mode:diagramMode(n.body)!,old:n})}>{diagramMode(n.body)} · {n.title}</button> v{n.version} {props.f.stale[n.key]?"· проверить связи":""}</div>)}
  {source&&<Studio {...props} source={source} close={()=>open(undefined)}/>}
 </section>;
}
