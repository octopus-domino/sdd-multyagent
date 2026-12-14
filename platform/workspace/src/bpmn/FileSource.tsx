import {lazy,Suspense,useRef,useState,useEffect} from "react";
const JsonCode=lazy(()=>import("./JsonCode"));

export function FileSource({name,value,onChange,disabled}:{name:string;value:string;onChange?:(text:string)=>void;disabled?:boolean}){
 const marker=useRef<HTMLDivElement>(null);
 const [visible,show]=useState(false);
 useEffect(()=>{
  if(!marker.current||visible)return;
  const observer=new IntersectionObserver(entries=>{
   if(entries.some(entry=>entry.isIntersecting)){show(true);observer.disconnect();}
  },{rootMargin:"200px"});
  observer.observe(marker.current);
  return ()=>observer.disconnect();
 },[visible,name]);
 if(!name.toLowerCase().endsWith(".json"))return onChange?
  <textarea rows={12} maxLength={12000} disabled={disabled} value={value} onChange={e=>onChange(e.target.value)}/>:<pre>{value}</pre>;
 if(!visible)return <div ref={marker} className="muted">JSON</div>;
 return <Suspense fallback={<p>Загрузка редактора JSON…</p>}>
  <JsonCode name={name} value={value} onChange={onChange} disabled={disabled}/>
 </Suspense>;
}
