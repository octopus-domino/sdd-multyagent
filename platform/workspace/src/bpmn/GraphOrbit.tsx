import {useState} from "react";
import type {Edge,Frame,Vertex} from "./product-network";

/** Two bounded rings around the selected object. Full neighbours remain keyboard accessible below. */
export function GraphOrbit({frame,current,nodes,reverse,select}:{frame:Frame;current:Vertex;nodes:Map<string,Vertex>;reverse:Map<string,Edge[]>;select:(k:string)=>void}){
 const [zoom,scale]=useState(1),[depth,expand]=useState(false);
 const points=new Map([[current.key,{x:450,y:260}]]);
 let layer=[current.key];
 const neighbours=(id:string)=>[...nodes.get(id)?.links??[],...reverse.get(id)??[]].map(e=>e.target);
 for(let d=1;d<=(depth?2:1);d++){
  layer=[...new Set(layer.flatMap(neighbours))].filter(k=>nodes.has(k)&&!points.has(k)).slice(0,8*d);
  const fraction=depth?d/2:1;
  layer.forEach((key,i)=>{
   const angle=Math.PI*2*i/layer.length;
   points.set(key,{x:450+360*fraction*Math.cos(angle),y:260+208*fraction*Math.sin(angle)});
  });
 }
 if(points.size===1)return null;
 return <div>
  <div className="pn-tools"><button onClick={()=>expand(!depth)} aria-pressed={depth}>{depth?"Два уровня":"Один уровень"}</button>
   <button aria-label="Уменьшить" onClick={()=>scale(Math.max(1,zoom-.25))}>−</button>
   <button aria-label="Увеличить" onClick={()=>scale(Math.min(3,zoom+.25))}>+</button>
   {points.size} из {nodes.size} · <span style={{color:"#a15316"}}>оранжевые требуют проверки</span></div>
  <div style={{overflow:"auto",maxHeight:510}}>
   <svg role="group" aria-label="Связи выбранного объекта" viewBox="0 0 900 520" style={{width:zoom*100+"%",minWidth:710,display:"block"}}>
    <defs><marker id="pn-arr" markerWidth="7" markerHeight="7" refX="5" refY="3" orient="auto"><path d="M0,0 L6,3 L0,6" fill="#6996a3"/></marker></defs>
    {[...points].map(([key,p])=>nodes.get(key)?.links.map((edge,i)=>{
      const q=points.get(edge.target);if(!q||edge.target===key)return null;
      const dx=q.x-p.x,dy=q.y-p.y,k=14/Math.hypot(dx,dy);
      return <line key={key+i} x1={p.x} y1={p.y} x2={q.x-dx*k} y2={q.y-dy*k} stroke="#6996a3" strokeWidth="1.5" markerEnd="url(#pn-arr)"><title>{edge.type}</title></line>;
    }))}
    {[...points].map(([key,p])=>{
     const n=nodes.get(key)!;
     return <g role="button" aria-label={n.title} tabIndex={0} key={key} style={{cursor:"pointer"}} onClick={()=>select(key)}
      onKeyDown={e=>{if(e.key==="Enter"||e.key===" "){e.preventDefault();select(key);}}} transform={'translate('+p.x+' '+p.y+')'}>
      <title>{n.title+" · "+n.source}</title>
      <rect x={-55} y={-13} width={110} height={48} fill="transparent"/>
      <circle r={key===current.key?16:10} fill={frame.stale[key]?"#b35116":key===current.key?"#113d53":"#187d83"} stroke="white" strokeWidth="2"/>
      <text y={31} textAnchor="middle" fontSize="13" fill="#143749" paintOrder="stroke" stroke="#fff" strokeWidth="4">{n.title.length>17?n.title.slice(0,16)+"…":n.title}</text>
     </g>;
    })}
   </svg>
  </div>
 </div>;
}
