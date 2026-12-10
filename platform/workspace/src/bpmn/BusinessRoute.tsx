import {useState} from "react";
import {businessRoute,type RouteNode,type RouteEdge} from "./business-route";
import {roles} from "./catalog";
const roleName=(role:string)=>roles.find(([key])=>key===role)?.[1]??(role||"Роль не назначена");
const category=(node:RouteNode)=>{
 if(node.type==="bpmn:StartEvent")return "Начало";
 if(node.type==="bpmn:EndEvent")return "Завершение";
 if(node.type==="bpmn:ParallelGateway")return "Параллельная работа / объединение";
 if(node.type.endsWith("Gateway"))return "Развилка";
 if(node.type==="bpmn:CallActivity"||node.type==="bpmn:SubProcess")return "Этап продукта";
 return node.kind==="AGENT"?"Цифровой двойник · "+roleName(node.role):node.kind==="HUMAN"?"Человек · "+roleName(node.role):"Автоматически";
};
export function BusinessRoute({nodes,edges,selected,onSelect,onOpenChild,onShowDiagram,disabled}:{nodes:RouteNode[];edges:RouteEdge[];selected:string|null;onSelect:(id:string)=>void;onOpenChild:(id:string)=>void;onShowDiagram:()=>void;disabled:boolean}){
 const [technical,setTechnical]=useState(false);
 const steps=businessRoute(nodes,edges,technical);
 const all=new Map(nodes.map(n=>[n.id,n]));
 const sequence=steps.filter(s=>s.reachable&&!s.type.endsWith("Gateway")&&!s.type.endsWith("Event"));
 const numbers=new Map(sequence.map((s,i)=>[s.id,i+1]));
 return <div className="business-route">
  <div className="route-heading"><div><h2>Маршрут работы</h2><p>Кто выполняет, что получается и куда передаётся результат.</p></div><button disabled={disabled} onClick={onShowDiagram}>Редактировать схему BPMN</button></div>
  <div className="route-options"><label className="bpmn-switch"><input type="checkbox" checked={technical} onChange={e=>setTechnical(e.target.checked)}/> Показать технические действия</label><small>Порядок обхода схемы, не состояние выполнения.</small></div>
  {steps.length===0&&<div className="empty"><h3>Добавьте первый шаг</h3><button onClick={onShowDiagram}>Открыть холст</button></div>}
  {steps.map(s=><article key={s.id} className={"route-step "+(s.id===selected?"selected ":"")+(s.type.endsWith("Gateway")?"route-decision":s.type.endsWith("Event")?"route-event":"route-"+s.kind.toLowerCase())}>
    <button className="route-step-main" disabled={disabled} onClick={()=>onSelect(s.id)}>
      <span className="route-number">{numbers.get(s.id)??(s.type.endsWith("Gateway")?"◇":"○")}</span>
      <span className="route-title"><small>{category(s)}{!s.reachable?" · Не связан с началом":""}</small><strong>{s.name||category(s)}</strong>{s.output&&<span className="route-output">Результат: {s.output}</span>}</span><span className="route-edit">Править</span>
    </button>
    {s.child&&<button className="route-open" disabled={disabled} onClick={()=>onOpenChild(s.child!)}>Открыть этап →</button>}
    {s.links.length>0&&<div className="route-links">{s.links.map((link,i)=>{
      const target=all.get(link.target);const back=steps.findIndex(x=>x.id===link.target)<=steps.findIndex(x=>x.id===s.id);
      return <div className="route-link" key={link.edgeIds.join("-")+i}>
       <button className="route-target" disabled={disabled} onClick={()=>onSelect(link.target)}><span>{back?"↶":"→"} {link.label}</span><strong>{target?.name||"Следующий шаг"}</strong></button>
       <button className="route-link-edit" disabled={disabled} title="Настроить переход" onClick={()=>onSelect(link.edgeIds[0])}>Править переход</button>
       {link.automatic.length>0&&<small>Автоматически: {link.automatic.join(" → ")}</small>}
      </div>;
    })}</div>}
   </article>)}
 </div>;
}
