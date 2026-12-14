/** Projection of the SAME BPMN graph, never a separate workflow engine. */
export type RouteNode={id:string;type:string;name:string;kind:string;role:string;operation:string;output:string;child?:string};
export type RouteEdge={id:string;type?:string;from:string;to:string;name:string;condition?:string;isDefault?:boolean};
export type RouteLink={target:string;label:string;edgeIds:string[];automatic:string[]};
export type RouteStep=RouteNode&{links:RouteLink[];reachable:boolean};
export const importantAutomation=new Set(["stage.receive","stage.register","kaneo.task.create","kaneo.task.createMany","kaneo.task.publish","git.pr.upsert","git.pr.await","sandbox.test","build.run","scan.run"]);
export const isAutomatic=(n:RouteNode)=>n.kind==="SERVICE"&&/Task$/.test(n.type);
const positive=(e:RouteEdge)=>{
 const v=(e.name+" "+(e.condition??"")).toLowerCase();
 if(/approve|pass|принять|акцепт|успех|согласован/.test(v)||e.name==="Да")return 0;
 if(e.isDefault||/rework|reject|fail|ошиб|доработ|отказ|замечан/.test(v))return 2;
 return 1;
};
export function businessRoute(nodes:RouteNode[],edges:RouteEdge[],showAutomation=false):RouteStep[]{
 const byId=new Map(nodes.map(n=>[n.id,n]));
 const outgoing=new Map<string,RouteEdge[]>(),incoming=new Map<string,number>();
 for(const e of edges){if(!byId.has(e.from)||!byId.has(e.to))continue;const list=outgoing.get(e.from)??[];list.push(e);outgoing.set(e.from,list);incoming.set(e.to,(incoming.get(e.to)??0)+1);}
 for(const rows of outgoing.values())rows.sort((a,b)=>positive(a)-positive(b));
 const visible=(n:RouteNode)=>showAutomation||!isAutomatic(n)||importantAutomation.has(n.operation)||(outgoing.get(n.id)?.length??0)!==1||(incoming.get(n.id)??0)!==1;
 const order:string[]=[],seen=new Set<string>();
 const visit=(id:string)=>{if(seen.has(id))return;seen.add(id);const n=byId.get(id);if(!n)return;if(visible(n))order.push(id);for(const e of outgoing.get(id)??[])visit(e.to);};
 nodes.filter(n=>n.type==="bpmn:StartEvent").forEach(n=>visit(n.id));
 const reached=new Set(seen);for(const n of nodes)visit(n.id);
 const links=(id:string):RouteLink[]=>{
  const result:RouteLink[]=[];
  for(const first of outgoing.get(id)??[]){
   let edge=first;const path=[edge.id],hidden:string[]=[],traversed=new Set([id]);const names=[edge.name];
   while(true){
    const target=byId.get(edge.to);if(!target)break;
    if(visible(target)||traversed.has(target.id)){result.push({target:target.id,label:names.filter(Boolean).join(" · ")||"Далее",edgeIds:path,automatic:hidden});break;}
    traversed.add(target.id);hidden.push(target.name||"Автоматическая операция");
    const next=outgoing.get(target.id)?.[0];if(!next)break;edge=next;path.push(edge.id);names.push(edge.name);
   }
  }
  return result;
 };
 return order.map(id=>({...byId.get(id)!,links:links(id),reachable:reached.has(id)}));
}

// A drawn vertical arrow always corresponds to a real sequence flow. Branches
// and cycles use named destinations instead of drawing across unrelated steps.
export function simpleFlow(nodes:RouteNode[],edges:RouteEdge[]){
 const steps=nodes.filter(n=>/Task$|Event$|Gateway$|SubProcess$|CallActivity$/.test(n.type));
 const ids=new Set(steps.map(n=>n.id));
 const flows=edges.filter(e=>(!e.type||e.type==="bpmn:SequenceFlow")&&ids.has(e.from)&&ids.has(e.to));
 const ordered=businessRoute(steps,flows,true);
 const numbers=new Map(ordered.map((n,i)=>[n.id,i]));
 return ordered.map((node,i)=>{
  const outgoing=flows.filter(e=>e.from===node.id);
  const next=outgoing.find(e=>numbers.get(e.to)===i+1);
  return {node,next,branches:outgoing.filter(e=>e!==next).map(edge=>({edge,index:numbers.get(edge.to)!})),
   incoming:flows.filter(e=>e.to===node.id&&numbers.get(e.from)!==i-1).map(e=>numbers.get(e.from)!)};
 });
}
