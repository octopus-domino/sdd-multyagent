import {useMemo,useState} from "react";
import type {Work} from "./runtime-api";
import {changes,exactEdit,diffLines,formats,hunks,recorded,saving,type TransferAudit,type Transfer} from "./rework-control";
import "./rework-control.css";

const size=(n:number)=>n.toLocaleString("ru")+" Б";
const value=(v:unknown)=>typeof v==="string"?v:v===undefined?"":JSON.stringify(v,null,2);
function FileDiff({before,after}:{before:unknown;after:unknown}){
 const [limit,setLimit]=useState(180);
 const rows=useMemo(()=>hunks(diffLines(value(before),value(after))).flatMap((group,i)=>group.map((line,j)=>({...line,break:i>0&&j===0}))),[before,after]);
 return <div className="rc-diff" tabIndex={0} aria-label="Сравнение строк до и после">
  {rows.slice(0,limit).map((line,i)=><div className={"rc-line rc-"+line.kind+(line.break?" rc-gap":"")} key={i}>
    <span>{line.left}</span><span>{line.right}</span><b>{line.kind==="delete"?"−":line.kind==="add"?"+":""}</b>
    <code>{line.text.replace(/\r?\n$/,"")}{line.text.endsWith("\r\n")?<small> CRLF</small>:!line.text.endsWith("\n")?<small> ∅</small>:null}</code>
  </div>)}
  {rows.length>limit&&<button type="button" onClick={()=>setLimit(n=>n+180)}>Показать ещё строки · осталось {rows.length-limit}</button>}
 </div>;
}
function Operations({path,before,after}:{path:Transfer;before?:unknown;after?:unknown}){
 return <>{!!path.ops?.length&&<ol className="rc-ops">{path.ops.map((op,i)=>{const fragment=exactEdit(op,before,after);return <li key={i}>
  {op.pointer!=null?<><code>{op.pointer}</code>{op.fromDraft&&" · из черновика"}</>:op.fix!=null?op.fix:
   <>Смещение {op.offset} · удалено {op.removed}, вставлено {op.inserted} ед. UTF-16</>}
  {fragment&&<details><summary>Фрагмент правки {i+1}</summary><pre className="rc-delete">− {fragment.before}</pre><pre className="rc-add">+ {fragment.after}</pre></details>}
 </li>})}</ol>}{path.more&&<small>Показаны первые 128 операций по файлу.</small>}</>;
}
function Comparison({work,audit}:{work:Work;audit:TransferAudit}){
 const list=useMemo(()=>changes(work),[work.inputs.previousRevision,work.inputs.artifact,work.result.artifact]);
 const [opened,setOpened]=useState<Set<string>>(new Set());
 if(!list)return <p>Нет обеих редакций для сравнения.</p>;
 const unchanged=Object.keys(audit.paths).filter(name=>!list.some(c=>c.target==="FILE:"+name));
 return <div className="rc-comparison">
  <p>Строки до и после · <span className="rc-delete">− удалено</span> <span className="rc-add">+ добавлено</span> · ∅ без перевода строки</p>
  {!list.length&&<p>Редакции совпадают.</p>}
  {list.map(change=>{
   const file=change.target.startsWith("FILE:")?change.title:"";
   const path=file&&Object.hasOwn(audit.paths,file)?audit.paths[file]:undefined;
   return <details key={change.target} onToggle={e=>{
    const open=e.currentTarget.open;
    setOpened(old=>{const next=new Set(old);if(open)next.add(change.target);else next.delete(change.target);return next;});
   }}>
    <summary>{change.title} · {change.kind==="ADDED"?"добавлено":change.kind==="REMOVED"?"удалено":"изменено"}
     {path&&" · "+formats(path)}{file&&audit.recovered?.includes(file)&&" · есть данные из черновика"}</summary>
    {opened.has(change.target)&&<>{path&&<Operations path={path} before={change.before} after={change.after}/>}<FileDiff before={change.before} after={change.after}/></>}
   </details>;
  })}
  {unchanged.map(name=><details key={name}><summary>{name} · {formats(audit.paths[name])} · без итоговых изменений</summary><Operations path={audit.paths[name]}/></details>)}
 </div>;
}

export function ReworkControl({work,live,filled=0}:{work:Work;live?:TransferAudit;filled?:number}){
 const done=work.state==="COMPLETE",audit=done?recorded(work):live;
 const [expanded,setExpanded]=useState(false);
 if(!audit){
  if(done||!["collective.integrate","agent.integrate","agent.rework"].includes(work.operation))return null;
  return <section className="rc-card"><h3>Контроль доработки</h3>
   <p>{filled>0?"Сохранено порций · "+filled+". ":""}{work.state==="UNKNOWN"?"Вызов остановлен. Сводка передачи недоступна.":"Ждём данных от исполнителя."}</p></section>;
 }
 const ratio=saving(audit);
 const metric=(label:string,number:string|number,note?:string)=><div><dt>{label}</dt><dd>{number}</dd>{note&&<small>{note}</small>}</div>;
 return <section className="rc-card" aria-label="Контроль доработки">
  <header><h3>Контроль доработки</h3><span>{done?"Редакция собрана":"В работе"}</span></header>
  {audit.importedFrom?<p role="status">Миграция завершена · {audit.importedFrom==="parts-1"?"сборка по частям":"объектная сборка"} · восстановлено порций {audit.restored}
    {!!audit.converted&&" · преобразовано файлов "+audit.converted}{!!audit.fragments&&" · сохранено фрагментов "+audit.fragments}</p>:
   !!audit.restored&&<p>Восстановлено порций · {audit.restored}</p>}
  {audit.retry&&<p role="status">Повтор со всеми замечаниями · правки пунктов из черновика
   {" · сохранено "+audit.retry.retained+" · заменено "+audit.retry.replaced}
   {!!audit.retry.omitted&&" · отозвано "+audit.retry.omitted}
   {!!audit.retry.pending&&" · требуют исправления "+audit.retry.pending}</p>}
  {!!audit.pending&&<p>Ждут решения после переноса · {audit.pending}</p>}
  <dl>
   {metric("Получено замечаний",audit.delivered==null?"Ожидается · "+audit.issues:audit.delivered+" из "+audit.issues,
    audit.pages?"Страницы MCP · "+audit.read+" из "+audit.pages:"Целиком в задании")}
   {metric("Ответов на замечания",audit.answered+" из "+audit.issues,"Включая сохранённые")}
   {metric("Точечные правки файлов",audit.edits)}
   {metric("Полные замены файлов",audit.full)}
   {metric("Новые файлы",audit.created,audit.open?"В сборке · "+audit.open:undefined)}
   {metric("Правки пунктов и полей",(audit.nodes??0)+(audit.fields??0))}
   {metric(audit.technical?"Размер ответа":"Передано по файлам",size(audit.bytes),audit.equivalent?"Целиком · "+size(audit.equivalent):undefined)}
   {metric(ratio!=null&&ratio<0?"Увеличение объёма":"Экономия объёма",ratio==null?"Нет сравнения":Math.abs(ratio).toLocaleString("ru")+" %")}
  </dl>
  <p className="rc-note">Учтены принятые порции с начала замеров. Правки из старого черновика и отклонённые ответы исключены. Объём сравнивается по размеру JSON в байтах.</p>
  {!done&&!!audit.checklist?.length&&<details><summary>Ответы по каждому замечанию</summary>
   <p className="rc-note">Показаны ответы автора до итоговой проверки редакции.</p>
   <ul>{audit.checklist.map(item=><li key={item.id}><strong>{item.id}</strong> · {item.target} · {item.status==="APPLIED"?"Внесено по оценке автора":item.status==="OPEN"?"Открыто":item.status==="REJECTED"?"Отклонено":"Ждём ответа"}</li>)}</ul>
  </details>}
  {!done&&Object.entries(audit.paths).map(([name,path])=><details key={name}><summary>{name} · {formats(path)}</summary><Operations path={path}/></details>)}
  {done&&<details onToggle={e=>setExpanded(e.currentTarget.open)}><summary>Посмотреть изменения по файлам и пунктам</summary>
   {expanded&&<Comparison work={work} audit={audit}/>}</details>}
 </section>;
}
