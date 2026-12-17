import {useEffect,useState} from "react";
import {ApiFailure,errorText} from "../api";
import {artifactNames} from "./RuntimeRoute";
import {adapt,recipes,revision as bmadRevision} from "./delivery";
import {readPractice,savePractice,type Directory,type Guidance} from "./practice-api";

const titles:Record<string,string>={review:"Ревью",consultation:"Консультация",integration:"Итоговая редакция",rework:"Доработка",
 boundaries:"Граничные условия",frontend:"Разработка интерфейса",accessibility:"Доступность","api-compatibility":"Совместимость API","data-integrity":"Целостность данных"};
export function PracticeEditor({token,team,role,editable,contract}:{contract:string;token:string;team:string;role:string;editable:boolean}){
 const [catalog,load]=useState<Directory>(),[draft,set]=useState<Guidance>(),[busy,wait]=useState(false);
 const [error,fail]=useState(""),[notice,tell]=useState(""),[history,choose]=useState(-1);
 useEffect(()=>{
   const c=new AbortController();
   void readPractice(token,team,-1,c.signal).then(result=>{
     if(!c.signal.aborted){load(result);set(result.revision.document);}
   }).catch(e=>{if(!c.signal.aborted)fail(errorText(e));});
   return ()=>c.abort();
 },[token,team]);
 if(!catalog||!draft)return <p role="status">{error||"Загрузка настроек команды…"}</p>;
 const {revision,skills}=catalog;
 const dirty=JSON.stringify(draft)!==JSON.stringify(revision.document);
 const update=(patch:Partial<Guidance>)=>{set({...draft,...patch});tell("");fail("");};
 const reset=(kind:"roles"|"instructions",key:string)=>{
   const next={...draft[kind]};delete next[key];update({[kind]:next});
 };
 const entry=(kind:"roles"|"instructions",key:string,text:string)=>{
   const next={...draft[kind]};
   next[key]=text;
   update({[kind]:next});
 };
 async function persist(){
   if(!draft||!editable||busy)return;
   wait(true);fail("");tell("");
   try{
     const saved=await savePractice(token,team,revision.version,draft);
     set(saved.document);load({revision:saved,latest:saved.version,skills});choose(-1);
     tell("Сохранена версия "+saved.version+". Для действующего запуска примените её в паспорте запуска.");
   }catch(e){fail(e instanceof ApiFailure&&e.status===409?"Кто-то уже обновил каталог. Сохраните свои правки отдельно и обновите страницу.":e instanceof ApiFailure&&e.code==="bpmn-practice-conflict"?"Конфликт обязательных правил. Сверьте строки @require и @forbid в проекте, роли и навыках.":e instanceof ApiFailure&&e.code==="bpmn-practice-invalid"?"Проверьте заполнение полей и уникальность названия навыка в пределах роли и этапа.":errorText(e));}
   finally{wait(false);}
 }
 async function restore(){
   if(history<0||busy)return;
   wait(true);fail("");
   try{const prior=await readPractice(token,team,history);set(prior.revision.document);tell("Загружена версия "+history+" как черновик. Для применения сохраните новую версию.");}
   catch(e){fail(errorText(e));}finally{wait(false);}
 }
 const standard=contract.split("## Границы решений и эскалация")[0].split("\n\n").slice(2).join("\n\n").trim();
 const executor=role==="frontend"?"developer":role;
 return <section className="panel practice-editor">
   <h2>Настройки двойника и навыки</h2>
   <p>{revision.version?"Версия команды "+revision.version+" · "+revision.actor+" · "+new Date(revision.createdAt).toLocaleString("ru-RU"):"Используются стандартные настройки."}</p>
   <p className="muted">{editable?"Правки всех ролей сохраняются одной версией. Новые запуски получат её автоматически.":"Изменять настройки может оператор команды."}</p>
   <fieldset disabled={busy||!editable}>
     <label>Паспорт роли в команде
       <textarea maxLength={6000} rows={11} value={draft.roles[role]??standard} onChange={e=>e.target.value===standard?reset("roles",role):entry("roles",role,e.target.value)}
         placeholder="Уточните зону ответственности, компетенции, границы решений и критерии результата"/>
     </label>
     <small>Меняйте миссию, компетенции, обязанности и критерии готовности. Границы решений, права доступа и обязательные проверки сохраняются.</small>
     {draft.roles[role]!==undefined&&<button type="button" onClick={()=>reset("roles",role)}>Вернуть стандарт роли</button>}
     <details><summary>Общие требования для всех ролей</summary>
       <label>Правила команды<textarea rows={4} maxLength={2000} value={draft.rules} onChange={e=>update({rules:e.target.value})}/></label>
     </details>
     <h3>Навыки из каталога</h3>
     {Object.entries(skills).filter(([id,s])=>role==="frontend"?id==="frontend":s.role===executor||s.role==="*").sort(([a],[b])=>a.localeCompare(b)).map(([id,s])=>
       <details key={id}><summary>{artifactNames[id]??titles[id]??id} · {s.role==="*"?"общий · ":""}{s.optional?draft.disabled.includes(id)?"выключен":"по выбору проекта":"обязательный"}{draft.instructions[id]?" · изменён":""}</summary>
         {s.optional&&<label className="inline"><input type="checkbox" checked={!draft.disabled.includes(id)}
           onChange={e=>update({disabled:e.target.checked?draft.disabled.filter(i=>i!==id):[...draft.disabled,id]})}/> Разрешить в проектах команды</label>}
         <label>Как выполнять операцию<textarea maxLength={2000} rows={4} value={draft.instructions[id]??s.instruction}
           onChange={e=>e.target.value===s.instruction?reset("instructions",id):entry("instructions",id,e.target.value)}/></label>
         {draft.instructions[id]!==undefined&&<button type="button" onClick={()=>reset("instructions",id)}>Вернуть стандарт</button>}
       </details>)}
     <h3>Свои навыки роли</h3>
     <p>Для явных ограничений используйте отдельные строки @require UNIT_TESTS или @forbid UNIT_TESTS. Противоречащие правила блокируют сохранение.</p>
     {editable&&recipes.some(s=>s.role===role)&&<details><summary>Адаптировать практику BMAD · {bmadRevision.slice(0,7)}</summary>
       <p>Выберите исходный файл из закреплённой версии. Проверка выполняется локально. Добавляется выключенный навык с проверенной формулировкой. Просмотрите его перед включением.</p>
       {recipes.filter(s=>s.role===role).map(item=><p key={item.sha}><a href={"https://github.com/bmad-code-org/BMAD-METHOD/blob/"+bmadRevision+"/"+item.file} target="_blank" rel="noreferrer">{item.name}</a> · {artifactNames[item.stage]}<br/>{item.instruction}</p>)}
       <input aria-label="Исходный файл BMAD" type="file" accept=".md" disabled={busy||draft.skills.length>=64} onChange={async e=>{
          const file=e.target.files?.[0];e.target.value="";if(!file)return;
          wait(true);
          try{
            if(file.size>64000)throw Error();
            const skill=await adapt(role,await file.text());
            if(draft.skills.some(s=>s.name===skill.name&&s.stage===skill.stage&&s.role===role)){fail("Навык уже есть в черновике.");return;}
            update({skills:[...draft.skills,skill]});tell("Навык добавлен в черновик и выключен.");
          }catch{fail("Файл не совпадает с закреплённой версией для этой роли. Проверьте исходник и доступность WebCrypto.");}
          finally{wait(false);}
       }}/>
     </details>}
     {draft.skills.map((s,i)=>{
       if(s.role!==role)return null;
       const change=(patch:Partial<typeof s>)=>update({skills:draft.skills.map((x,j)=>j===i?{...x,...patch}:x)});
       return <div key={i} className="practice-skill">
         <label>Название<input value={s.name} maxLength={100} onChange={e=>change({name:e.target.value})}/></label>
         <label>Этап<select value={s.stage} onChange={e=>change({stage:e.target.value})}>
           <option value="">Все этапы этой роли</option>
           {Object.entries(artifactNames).map(([id,title])=><option key={id} value={id}>{title}</option>)}
         </select></label>
         <label>Что сделать и как проверить<textarea rows={3} maxLength={2000} value={s.instruction} onChange={e=>change({instruction:e.target.value})}/></label>
         <label className="inline"><input type="checkbox" checked={s.enabled} onChange={e=>change({enabled:e.target.checked})}/> Включён для команды</label>
         <button type="button" onClick={()=>update({skills:draft.skills.filter((_,j)=>i!==j)})}>Убрать навык</button>
       </div>;
     })}
     {editable&&<button type="button" disabled={draft.skills.length>=64} onClick={()=>update({skills:[...draft.skills,{name:"",instruction:"",role,stage:"",enabled:true}]})}>+ Добавить навык</button>}
     {editable&&revision.version>0&&<details><summary>Восстановить предыдущую версию команды</summary>
       <select aria-label="Версия команды" value={history} onChange={e=>choose(Number(e.target.value))}><option value={-1}>Выберите версию</option>
         {Array.from({length:revision.version},(_,k)=>revision.version-1-k).map(v=><option key={v} value={v}>{v?"Версия "+v:"Стандарт платформы"}</option>)}
       </select>
       <button type="button" disabled={dirty||history<0} onClick={()=>void restore()}>Загрузить в черновик</button>
     </details>}
   </fieldset>
   {error&&<p role="alert" className="notice error">{error}</p>}
   {notice&&<p role="status" className="notice">{notice}</p>}
   {editable&&<div className="practice-actions">
     <button type="button" className="primary" disabled={!dirty||busy} onClick={()=>void persist()}>{busy?"Подождите…":"Сохранить версию команды"}</button>
     <button type="button" disabled={!dirty||busy} onClick={()=>{set(revision.document);tell("");fail("");}}>Отменить правки</button>
   </div>}
 </section>;
}
