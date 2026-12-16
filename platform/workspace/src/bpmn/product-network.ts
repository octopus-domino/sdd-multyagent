export type Edge={type:string;target:string};
export type Note={kind?:string;expected?:string;baseVersion?:number;id:string;title:string;body:string;links:Edge[];file:string;share:boolean;delete?:boolean};
export type Vertex=Note&{key:string;kind:string;source:string;version:number;sha:string};
export type Patch={base:string;project:string;notes:Note[];paths:string[];ref:string};
export type Frame={nodes:Vertex[];head:string;version:number;project:string;stale:Record<string,string[]>;
 history:{source:string;at:string;actor:string;ref:string;version:number}[];
 pending:{id:string;author:string;base:string;patch:Patch}[]};
export const relations:Record<string,string>={depends:"зависит от",implements:"реализует",verifies:"проверяет",documents:"описывает",uses:"использует",decides:"обосновывает",supersedes:"заменяет"};
export function indexGraph(frame:Frame){
 const nodes=new Map(frame.nodes.map(n=>[n.key,n])),reverse=new Map<string,Edge[]>();
 for(const n of frame.nodes)for(const e of n.links){
  const list=reverse.get(e.target)??[];
  list.push({type:e.type,target:n.key});reverse.set(e.target,list);
 }
 return {nodes,reverse};
}
export function impact(reverse:Map<string,Edge[]>,roots:string[]){
 const seen=new Set(roots);
 for(const key of seen)for(const e of reverse.get(key)??[])seen.add(e.target);
 return seen;
}
export function delta(before:Frame,after:Frame){
 const old=indexGraph(before).nodes,current=indexGraph(after).nodes;
 return [...new Set([...old.keys(),...current.keys()])].flatMap(key=>{
  const a=old.get(key),b=current.get(key);
  const state=!a?"Добавлено":!b?"Удалено":a.sha!==b.sha?"Изменено":
   String(before.stale[key])!==String(after.stale[key])?"Статус изменён":"";
  return state?[{key,state,a,b}]:[];
 });
}
