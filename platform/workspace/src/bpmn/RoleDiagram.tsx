import {SimpleFlow} from "./SimpleFlow";
import {useId,useMemo,useRef,useState} from "react";
import {projectDiagram,type LayoutNode} from "./lane-layout";
import {kindColors,kindLabels,roleVisual} from "./role-visuals";
import type {RouteNode,RouteEdge} from "./business-route";

function wrapWords(text:string,max=22){
 const result:string[]=[];let line="";
 for(const word of text.split(/\s+/)){
  if(!word)continue;
  if(line&&(line+" "+word).length>max){result.push(line);line="";}
  if(word.length>max){for(let i=0;i<word.length;i+=max){const part=word.slice(i,i+max);if(part.length===max)result.push(part);else line=part;}}
  else line+=(line?" ":"")+word;
 }
 if(line)result.push(line);
 return result.length>3?[...result.slice(0,2),result[2].slice(0,max-1)+"…"]:result;
}
function Shape({node,selected,onSelect,onOpen}:{node:LayoutNode;selected:boolean;onSelect:()=>void;onOpen:()=>void}){
 const c=kindColors[node.visual],role=roleVisual(node.visual,node.role,node.operation);
 const event=/Event$/.test(node.type),gateway=/Gateway$/.test(node.type),data=/DataObjectReference$|DataStoreReference$/.test(node.type);
 const task=!event&&!gateway&&!data,stroke=selected?"#1263a1":c.stroke;
 return <g transform={"translate("+node.x+" "+node.y+")"} className="role-diagram-node" role="button" tabIndex={0} aria-label={(node.name||node.id)+" · "+kindLabels[node.visual]+" · "+role.label}
  onClick={onSelect} onDoubleClick={onOpen} onKeyDown={e=>{if(e.key==="Enter"||e.key===" "){e.preventDefault();onSelect();}}}>
  <title>{node.name||node.id} · {kindLabels[node.visual]}{task?" · "+role.label:""}</title>
  {event?<circle cx={node.width/2} cy={node.height/2} r={node.width/2-2} fill={c.fill} stroke={stroke} strokeWidth={node.type==="bpmn:EndEvent"?4:selected?3:1.6}/>:
   gateway?<><path d={"M"+node.width/2+" 1L"+(node.width-1)+" "+node.height/2+"L"+node.width/2+" "+(node.height-1)+"L1 "+node.height/2+"Z"} fill={c.fill} stroke={stroke} strokeWidth={selected?3:1.6}/><text x={node.width/2} y={node.height/2+6} fontSize={20} textAnchor="middle" fill={c.ink}>{node.type==="bpmn:ParallelGateway"?"+":node.type==="bpmn:InclusiveGateway"?"○":"×"}</text></>:
   <rect width={node.width} height={node.height} rx={data?2:9} fill={c.fill} stroke={stroke} strokeWidth={selected?3:node.visual==="STAGE"?3:1.6}/>}
  {task&&<><g transform="translate(9 7) scale(.72)" fill="none" stroke={c.ink} strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><path d={role.path}/></g>
   <text x="30" y="19" fontSize="10" fontWeight="650" fill={c.ink}>{node.visual==="AGENT"?"ИИ · ":node.visual==="HUMAN"?"Человек · ":""}{role.short||kindLabels[node.visual]}</text></>}
  {wrapWords(node.name||(event?(node.type==="bpmn:StartEvent"?"Начало":"Конец"):node.id),task?24:17).map((line,i)=><text key={i} x={node.width/2} y={task?38+i*15:node.height+14+i*12} fontSize={task?12:10} textAnchor="middle" fill="#24394a">{line}</text>)}
 </g>;
}
export function RoleDiagram({nodes,edges,withLanes,selected,onSelect,onOpenChild,onNative,readOnly=false}:{readOnly?:boolean;nodes:RouteNode[];edges:RouteEdge[];withLanes:boolean;selected:string|null;onSelect:(id:string)=>void;onOpenChild:(id:string)=>void;onNative:()=>void}){
 if(!withLanes)return <SimpleFlow {...{nodes,edges,selected,onSelect,onOpenChild,onNative,readOnly}}/>;
 return <LaneDiagram {...{nodes,edges,selected,onSelect,onOpenChild,onNative,readOnly,withLanes}}/>;
}
function LaneDiagram({nodes,edges,selected,onSelect,onOpenChild,onNative,readOnly,withLanes}:Parameters<typeof RoleDiagram>[0]){
 const id=useId().replace(/:/g,""),viewport=useRef<HTMLDivElement>(null),[zoom,setZoom]=useState(1);
 const diagram=useMemo(()=>projectDiagram(nodes,edges,withLanes),[nodes,edges,withLanes]);
 function fit(){const w=viewport.current?.clientWidth??800;setZoom(Math.min(1,Math.max(1,w-24)/diagram.width,Math.max(1,(viewport.current?.clientHeight??600)-24)/diagram.height));}
 return <section className="role-diagram">
  <div className="role-diagram-toolbar"><strong>{withLanes?"Дорожки ответственности":"Компактная схема"}</strong><div className="actions">
   <button onClick={()=>setZoom(z=>Math.min(z,Math.max(.01,z/1.2)))}>−</button><button onClick={fit}>Вписать</button><button onClick={()=>setZoom(z=>Math.min(2,z*1.2))}>+</button><button onClick={()=>setZoom(1)}>100%</button>
   <small>{Math.round(zoom*100)}%</small></div></div>
  <p className="muted tiny">{readOnly?"Выберите подпроцесс, чтобы открыть его схему.":"Выберите блок или стрелку для изменения свойств. Для перемещения блоков нажмите «Редактировать на холсте»."}</p>
  {diagram.failed.length>0&&<p className="notice error">Не удалось безопасно проложить {diagram.failed.length} соединений. Они не удалены из BPMN. <button onClick={onNative}>Открыть исходную схему</button></p>}
  <div className="role-diagram-viewport" ref={viewport}>
   <svg width={diagram.width*zoom} height={diagram.height*zoom} viewBox={"0 0 "+diagram.width+" "+diagram.height} xmlns="http://www.w3.org/2000/svg" aria-label="BPMN: визуальная раскладка">
    <defs><marker id={id+"arrow"} viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0 0L10 5 0 10z" fill="#526779"/></marker></defs>
    {diagram.lanes.map((lane,i)=><g key={lane.id}><rect x="1" y={lane.y} width={diagram.width-2} height={lane.height} fill={i%2?"#f8fafc":"#fff"} stroke="#d4dfe8"/><rect x="1" y={lane.y} width="204" height={lane.height} fill={kindColors[lane.visual].fill} stroke="#d4dfe8"/>
     {wrapWords(lane.label,24).map((line,j)=><text key={j} x="14" y={lane.y+32+j*16} fill={kindColors[lane.visual].ink} fontSize="13" fontWeight="650">{line}</text>)}
     {lane.subtitle&&<text x="14" y={lane.y+88} fontSize="11" fill={kindColors[lane.visual].ink}>{lane.subtitle}</text>}</g>)}
    {diagram.edges.map(e=>{const d=e.points.map(p=>p.x+","+p.y).join(" ");return <g className="role-diagram-edge" key={e.id} role="button" tabIndex={0} aria-label={e.label||"Переход "+e.from+" → "+e.to} onClick={()=>onSelect(e.id)} onKeyDown={event=>{if(event.key==="Enter"||event.key===" "){event.preventDefault();onSelect(e.id);}}}>
     <title>{e.label||"Переход"} · {e.from} → {e.to}</title><polyline points={d} fill="none" stroke="transparent" strokeWidth="16" pointerEvents="stroke"/>
     <polyline points={d} fill="none" stroke={selected===e.id?"#1263a1":"#526779"} strokeWidth={selected===e.id?3:1.5} markerEnd={"url(#"+id+"arrow)"} pointerEvents="none"/>
     {e.label&&e.labelAt&&<text x={e.labelAt.x} y={e.labelAt.y} textAnchor="middle" fontSize="10" fill="#34495b" stroke="#fff" strokeWidth="3" paintOrder="stroke">{e.label.length>24?e.label.slice(0,23)+"…":e.label}</text>}
    </g>;})}
    {diagram.nodes.map(n=><Shape key={n.id} node={n} selected={selected===n.id} onSelect={()=>onSelect(n.id)} onOpen={()=>{if(n.child)onOpenChild(n.child);else onSelect(n.id);}}/>)}
   </svg>
  </div>
 </section>;
}
