import {useRef,useState} from "react";
import {errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import {checkAdmission,publish,type Admission,type Publication} from "./runtime-api";
export function PublicationPanel({connection,draftId,version,dirty,onClose,onFocus}:{connection:AuthoringConnection;draftId:string;version?:number;dirty:boolean;onClose:()=>void;onFocus:(id:string,draftId?:string)=>void}){
 const [checked,setChecked]=useState<{version:number;result:Admission}|null>(null),[published,setPublished]=useState<Publication|null>(null),[busy,setBusy]=useState(false),[error,setError]=useState("");
 const request=useRef<{version:number;id:string}|null>(null);
 async function check(){if(version===undefined||dirty)return;setBusy(true);setError("");setChecked(null);setPublished(null);try{const result=await checkAdmission(connection,draftId);setChecked({version,result});}catch(e){setError(errorText(e));}finally{setBusy(false);}}
 async function deploy(){if(version===undefined||dirty||checked?.version!==version||!checked.result.ready)return;setBusy(true);setError("");try{
  const id=request.current?.version===version?request.current.id:crypto.randomUUID();request.current={version,id};
  const result=await publish(connection,draftId,id,version,checked.result.versions);setPublished(result);
 }catch(e){setError(errorText(e));}finally{setBusy(false);}}
 return <section className="panel bpmn-admission">
 <div className="panel-heading"><div><h2>Публикация процесса</h2><p>Проверяются сохранённые редакции всего пакета и привязки подпроцессов.</p></div><button onClick={onClose}>Закрыть</button></div>
 <p className="notice">Сейчас разрешён только диагностический маршрут чтения истории Kaneo и проверки её текста человеком. Создание задач, цифровые двойники, GitHub и выпуск не допущены. Публикация не запускает процесс.</p>
 {dirty||version===undefined?<p>Сначала сохраните изменения.</p>:<button className="primary" disabled={busy} onClick={()=>void check()}>Проверить допуск к исполнению</button>}
 {checked&&checked.version===version&&!dirty&&<div>{checked.result.ready?<><p>Модель соответствует доступному профилю чтения.</p><button disabled={busy||!!published} className="primary" onClick={()=>void deploy()}>Опубликовать редакцию {version}</button></>:<><h3>Публикация заблокирована</h3>{checked.result.issues.map((i,n)=><div className="bpmn-issue" key={n}><span>{i.message}</span>{i.activity&&<button onClick={()=>onFocus(i.activity,i.draftId)}>Показать шаг</button>}</div>)}</>}</div>}
 {published&&<p className="notice">Редакция {published.draftVersion} опубликована в Flowable. Для запуска откройте «Исполнение».</p>}
 {error&&<p role="alert" className="notice error">{error}</p>}
 </section>;
}
