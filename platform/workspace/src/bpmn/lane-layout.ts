import type {RouteNode,RouteEdge} from "./business-route.ts";
import {visualKind,roleVisual,kindLabels,type VisualKind} from "./role-visuals.ts";
import {routeOrthogonal,labelPosition,segmentHits,type Point,type Obstacle} from "./edge-router.mjs";

export type LayoutNode=RouteNode&Obstacle&{visual:VisualKind;lane:string};
export type Lane={id:string;label:string;subtitle:string;y:number;height:number;visual:VisualKind};
export type LayoutEdge=RouteEdge&{points:Point[];label:string;labelAt?:Point};
export type DiagramLayout={nodes:LayoutNode[];lanes:Lane[];edges:LayoutEdge[];failed:string[];width:number;height:number};
const roleOrder=["analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security","product"];
const size=(n:RouteNode)=>/Event$/.test(n.type)?{width:38,height:38}:/Gateway$/.test(n.type)?{width:48,height:48}:
 /DataObjectReference$|DataStoreReference$/.test(n.type)?{width:70,height:70}:{width:174,height:88};
export function conditionLabel(e:RouteEdge){
 if(e.name)return e.name;
 if(e.isDefault)return "Иначе";
 try{
  const c=JSON.parse(e.condition??"");
  const values:Record<string,string>={APPROVE:"Согласовано",REWORK:"Доработка",REJECT:"Отклонено",PASS:"PASS",FAIL:"FAIL",
   COMPLETE:"Все согласованы",ANALYST:"Аналитик",ARCHITECT:"Архитектор",LEAD:"ИТ-лид",DEVELOPER:"Разработчик",
   PEER:"Ревьюер",QA:"QA",SDET:"SDET",DEVOPS:"DevOps",OPERATIONS:"Сопровождение",PRODUCT:"Владелец продукта",SECURITY:"ИБ"};
  return values[c.value]??String(c.value??"");
 }catch{return "";}
}
export function projectDiagram(input:RouteNode[],inputEdges:RouteEdge[],withLanes:boolean):DiagramLayout{
 const byId=new Map(input.map(n=>[n.id,n]));
 const allEdges=inputEdges.filter(e=>byId.has(e.from)&&byId.has(e.to));
 const failed=inputEdges.filter(e=>!byId.has(e.from)||!byId.has(e.to)).map(e=>e.id);
 const outgoing=new Map<string,RouteEdge[]>(),incoming=new Map<string,RouteEdge[]>();
 for(const e of allEdges){outgoing.set(e.from,[...outgoing.get(e.from)??[],e]);incoming.set(e.to,[...incoming.get(e.to)??[],e]);}
 const ranks=new Map<string,number>(),order:string[]=[];
 const visit=(roots:string[],offset=0)=>{
  const queue=roots.map(id=>({id,rank:offset}));
  for(let i=0;i<queue.length;i++){
   const {id,rank}=queue[i];if(ranks.has(id))continue;ranks.set(id,rank);order.push(id);
   for(const e of outgoing.get(id)??[])queue.push({id:e.to,rank:rank+1});
  }
 };
 visit(input.filter(n=>n.type==="bpmn:StartEvent").map(n=>n.id));
 for(const n of input)if(!ranks.has(n.id))visit([n.id],Math.max(0,...ranks.values())+1);
 const visual=new Map(input.map(n=>[n.id,visualKind(n.type,n.kind)]));
 const laneKey=(n:RouteNode)=>{
  const k=visual.get(n.id)!;
  if(k==="AGENT"||k==="HUMAN")return k+":"+(n.role||"unassigned");
  if(k==="SERVICE")return "SERVICE";
  if(k==="STAGE")return "STAGE";
  // A decision immediately after a task belongs to that task's responsibility; mixed joins stay in control.
  const prior=incoming.get(n.id)??[];
  if(/Gateway$/.test(n.type)&&prior.length===1){
   const source=byId.get(prior[0].from)!;const sk=visual.get(source.id);
   if(sk==="AGENT"||sk==="HUMAN")return sk+":"+(source.role||"unassigned");
   if(sk==="SERVICE")return "SERVICE";
  }
  return "CONTROL";
 };
 const lanes:Lane[]=[];const nodes:LayoutNode[]=[];
 const colWidth=248,rowHeight=150;
 if(withLanes){
  const groups=new Map<string,string[]>();
  for(const id of order){const key=laneKey(byId.get(id)!);groups.set(key,[...groups.get(key)??[],id]);}
  const index=(key:string)=>{
   if(key==="CONTROL")return -2;if(key==="SERVICE")return -1;if(key==="STAGE")return 100;
   const [k,r]=key.split(":");const i=roleOrder.indexOf(r);return (i<0?90:i*2)+(k==="HUMAN"?1:0);
  };
  let top=28;
  for(const [key,ids] of [...groups.entries()].sort((a,b)=>index(a[0])-index(b[0])||a[0].localeCompare(b[0]))){
   const [kind,role]=key.split(":") as [VisualKind,string|undefined];const slots=new Map<number,number>();
   for(const id of ids){
    const n=byId.get(id)!,rank=ranks.get(id)!,slot=slots.get(rank)??0,s=size(n);slots.set(rank,slot+1);
    nodes.push({...n,...s,x:232+rank*colWidth+(174-s.width)/2,y:top+38+slot*rowHeight+(88-s.height)/2,visual:visual.get(id)!,lane:key,round:/Event$|Gateway$/.test(n.type)});
   }
   const height=Math.max(1,...slots.values())*rowHeight+24;
   lanes.push({id:key,label:role?roleVisual(kind,role,"").label:kindLabels[kind],subtitle:role?kindLabels[kind]:"",y:top,height,visual:kind});top+=height;
  }
 }else{
  const cols=Math.max(3,Math.min(6,Math.ceil(Math.sqrt(Math.max(1,input.length)))));
  order.forEach((id,i)=>{const n=byId.get(id)!,s=size(n),col=i%cols,row=Math.floor(i/cols);
   nodes.push({...n,...s,x:80+col*colWidth+(174-s.width)/2,y:80+row*rowHeight+(88-s.height)/2,visual:visual.get(id)!,lane:"",round:/Event$|Gateway$/.test(n.type)});
  });
 }
 // Lane captions are actual obstacles in projection geometry. Connections never enter the header.
 const obstacles:Obstacle[]=[...nodes,...lanes.map((lane,i)=>({id:"__sdd_lane_header_"+i,x:0,y:lane.y,width:204,height:lane.height}))];
 const specs=allEdges.map(e=>({id:e.id,source:e.from,target:e.to}));
 let routed=routeOrthogonal(obstacles,specs,12);
 if(routed.failed.length){const tighter=routeOrthogonal(obstacles,specs,5);if(tighter.failed.length<routed.failed.length)routed=tighter;}
 failed.push(...routed.failed);
 const allPaths=Object.values(routed.routes),labels=[...obstacles];const edges:LayoutEdge[]=[];
 for(const e of allEdges){
  const points=routed.routes[e.id];if(!points)continue;
  if(points.some((p,i)=>i>0&&obstacles.some(o=>o.id!==e.from&&o.id!==e.to&&segmentHits(points[i-1],p,o)))){failed.push(e.id);continue;}
  const label=conditionLabel(e),w=Math.min(170,Math.max(30,label.length*7+14));
  const pos=label?labelPosition(points,w,20,labels,allPaths):null;
  if(pos)labels.push({...pos,id:"__sdd_label_"+e.id});
  edges.push({...e,points,label,labelAt:pos?{x:pos.x+w/2,y:pos.y+10}:undefined});
 }
 const width=Math.max(640,...nodes.map(n=>n.x+n.width+95),...edges.flatMap(e=>e.points.map(p=>p.x+50)));
 const height=Math.max(280,...nodes.map(n=>n.y+n.height+80),...lanes.map(l=>l.y+l.height+30),...edges.flatMap(e=>e.points.map(p=>p.y+50)));
 return {nodes,lanes,edges,failed:[...new Set(failed)],width,height};
}
