import {useRef,type CSSProperties} from "react";
import {simpleFlow,type RouteNode,type RouteEdge} from "./business-route";
import {conditionLabel} from "./lane-layout";
import {kindColors,kindLabels,roleVisual,visualKind} from "./role-visuals";
import "./simple-flow.css";

function title(n:RouteNode){
 return n.name||({"bpmn:StartEvent":"Начало","bpmn:EndEvent":"Завершение","bpmn:ParallelGateway":"Параллельные ветви","bpmn:ExclusiveGateway":"Выбор пути"} as Record<string,string>)[n.type]||n.id;
}
const number=(i:number)=>String(i+1).padStart(2,"0");

export function SimpleFlow({nodes,edges,selected,onSelect,onOpenChild,onNative,readOnly}:{
 nodes:RouteNode[];edges:RouteEdge[];selected:string|null;onSelect:(id:string)=>void;onOpenChild:(id:string)=>void;onNative:()=>void;readOnly:boolean;
}){
 const rows=simpleFlow(nodes,edges);
 const refs=useRef<(HTMLButtonElement|null)[]>([]);
 function jump(index:number){
  const button=refs.current[index];
  button?.focus({preventScroll:true});
  button?.scrollIntoView({block:"center",inline:"nearest"});
 }
 return <section className="simple-flow" aria-label="Упрощённая схема процесса">
  {!rows.length&&<button onClick={onNative}>{readOnly?"Открыть исходную схему":"Добавить шаги на холсте"}</button>}
  {rows.map(({node,next,branches,incoming},i)=>{
   const kind=visualKind(node.type,node.kind),role=roleVisual(kind,node.role,node.operation);
   const palette=kindColors[kind],gateway=node.type.endsWith("Gateway"),event=node.type.endsWith("Event");
   const parallel=node.type==="bpmn:ParallelGateway";
   const caption=gateway?(parallel?"Параллельно":node.type==="bpmn:InclusiveGateway"?"Одна или несколько ветвей":"Условие"):
    kindLabels[kind]+(kind==="STAGE"?"":" · "+role.label);
   const open=()=>node.child&&readOnly?onOpenChild(node.child):onSelect(node.id);
   return <div key={node.id} className="sf-row" style={{"--tint":palette.fill,"--line":palette.stroke,"--ink":palette.ink} as CSSProperties}>
    <div className="sf-in">{[...new Set(incoming)].map(index=><button key={index} onClick={()=>jump(index)} title={title(rows[index].node)}>Из шага {number(index)} →</button>)}</div>
    <div className="sf-center">
     <button ref={el=>{refs.current[i]=el;}} className={"sf-step"+(event?" sf-event":"")+(gateway?" sf-gate":"")} aria-pressed={selected===node.id} onClick={open}>
      <span className="sf-no">{number(i)}</span>
      {!event&&(gateway?<span className="sf-diamond"><b>{parallel?"+":node.type==="bpmn:InclusiveGateway"?"○":"×"}</b></span>:
       <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round"><path d={role.path}/></svg>)}
      <span>{!event&&<small>{caption}</small>}<strong>{title(node)}</strong></span>
      {node.child&&readOnly&&<span aria-label="Открыть подпроцесс">›</span>}
     </button>
     {node.child&&!readOnly&&<button className="sf-child" onClick={()=>onOpenChild(node.child!)}>Открыть подпроцесс →</button>}
     {next&&<button className="sf-arrow" aria-pressed={selected===next.id} aria-label={(conditionLabel(next)||"Переход")+" к шагу "+number(i+1)}
       onClick={()=>readOnly?jump(i+1):onSelect(next.id)}>{conditionLabel(next)|| (parallel&&branches.length?"Параллельно":"")}</button>}
    </div>
    <div className="sf-out">{branches.map(({edge,index})=><div key={edge.id}>
     <button className="sf-link" aria-pressed={selected===edge.id} onClick={()=>readOnly?jump(index):onSelect(edge.id)}>
      {conditionLabel(edge)||(parallel?"Параллельно":index<=i?"Возврат":"Переход")}
     </button>
     <button className="sf-target" onClick={()=>jump(index)}>{index<=i?"↶":"→"} {number(index)} · {title(rows[index].node)}</button>
    </div>)}</div>
   </div>;
  })}
 </section>;
}
