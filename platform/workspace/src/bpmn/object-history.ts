import {decode,fields} from "./formal.ts";
import type {Graph,Vertex,Snapshot} from "./project-graph.ts";

type Change={label:string;before?:string;after?:string};
type Event={snapshot:Snapshot;item?:Vertex;label:string;changes:Change[]};
function compare(graph:Graph,a:Vertex,b:Vertex){
 const changes:Change[]=[];
 function add(label:string,before?:string,after?:string){
  if(before!==after)changes.push({label,before,after});
 }
 const x=a.node,y=b.node;
 const old=decode(x.kind,x.statement),now=decode(y.kind,y.statement);
 add("Название",x.title,y.title);
 add("Тип",x.kind,y.kind);
 if(old&&now&&x.kind===y.kind){
  for(const [key,label] of Object.entries(fields(y.kind)))add(label,old[key],now[key]);
 }else add("Описание",x.statement,y.statement);
 add("Операция API",x.operationId,y.operationId);
 add("Файл",x.file,y.file);
 if(x.file&&x.file===y.file){
  const source=(v:Vertex)=>graph.snapshots.get(v.view.revision.id)?.doc?.files[x.file!];
  if(source(a)!==source(b))changes.push({label:"Содержимое файла",before:source(a)==null?"Нет файла":"Предыдущая версия",after:source(b)==null?"Нет файла":"Новая версия"});
 }
 const links=(v:Vertex)=>new Map(v.node.links.map(id=>{
  const to=graph.resolve(id,v.view.revision.id);
  return [id,to?{pin:to.view.revision.id===v.view.revision.id?"local":to.key,title:to.node.title+" · ред. "+to.view.revision.version}:undefined] as const;
 }));
 const left=links(a),right=links(b);
 for(const id of new Set([...left.keys(),...right.keys()])){
  const from=left.get(id),to=right.get(id);
  if(left.has(id)===right.has(id)&&from?.pin===to?.pin)continue;
  const unknown="Источник не определён · "+id;
  changes.push({label:left.has(id)&&right.has(id)?"Источник связи":"Связь",
   before:left.has(id)?from?.title??unknown:undefined,after:right.has(id)?to?.title??unknown:undefined});
 }
 const standard=new Set(["id","kind","title","statement","file","operationId","links"]);
 for(const key of new Set([...Object.keys(x),...Object.keys(y)])){
  if(!standard.has(key)&&JSON.stringify(x[key])!==JSON.stringify(y[key]))
   changes.push({label:"Дополнительное поле · "+key,before:Object.hasOwn(x,key)?"Было задано":"Отсутствовало",after:Object.hasOwn(y,key)?"Изменено":"Удалено"});
 }
 return changes;
}

// A document version is evidence for an object change only when the adjacent snapshot is readable.
export function objectHistory(graph:Graph,selected:Vertex){
 const timeline:Event[]=[];
 const snapshots=[...graph.snapshots.values()].filter(s=>s.view.revision.type===selected.view.revision.type)
  .sort((a,b)=>a.view.revision.version-b.view.revision.version);
 let previous:Vertex|undefined,version=0,seen=false,known=true;
 for(const snapshot of snapshots){
  const n=snapshot.view.revision.version;
  const item=snapshot.items.find(v=>v.node.id===selected.node.id);
  if(n!==version+1)known=false;
  version=n;
  if(!snapshot.doc){
   timeline.push({snapshot,label:"Редакция недоступна",changes:[]});
   known=false;previous=undefined;continue;
  }
  if(!known&&(item||seen))timeline.push({snapshot,item,label:"Нет данных для сравнения",changes:[]});
  else if(item&&!previous)timeline.push({snapshot,item,label:seen?"Объект снова появился":"Создан",changes:[]});
  else if(!item&&previous)timeline.push({snapshot,label:"Удалён",changes:[]});
  else if(item&&previous){
   const changes=compare(graph,previous,item);
   if(changes.length)timeline.push({snapshot,item,label:"Изменён",changes});
  }
  if(item)seen=true;
  previous=item;known=true;
 }
 return timeline.reverse();
}
