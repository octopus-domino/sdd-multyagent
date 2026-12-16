import {indexGraph,relations,type Frame,type Vertex,type Note} from "./product-network.ts";

export const kinds:Record<string,string>={
 GOAL:"Цель",REQUIREMENT:"Требование",CONSTRAINT:"Ограничение",DECISION:"Решение",TABLE:"Таблица решений",
 MACHINE:"Состояния",COMPONENT:"Компонент",API:"Контракт",DATA:"Данные",SCREEN:"Экран",
 TEST:"Проверка",DELIVERY:"Поставка",OPERATION:"Эксплуатация"
};
export type Spec={fields:string[];domains:string[][];initial?:string;rows:string[][];examples:string[][]};
export function spec(n:Pick<Note,"kind"|"body">):Spec|undefined{
 if(n.kind!=="TABLE"&&n.kind!=="MACHINE")return;
 try{
  const x=JSON.parse(n.body);
  const fields=n.kind==="TABLE"?x.fields:["Состояние","Событие"];
  const domains=n.kind==="TABLE"?x.domains:[x.states,x.events];
  const strings=(a:unknown)=>Array.isArray(a)&&a.length>0&&a.every(v=>typeof v==="string");
  if(!strings(fields)||!Array.isArray(domains)||!domains.every(strings)||domains.length!==fields.length||
     ![x.rows,x.examples].every(a=>Array.isArray(a)&&a.every(strings))||
     n.kind==="MACHINE"&&typeof x.initial!=="string")return;
  return {fields,domains,rows:x.rows,examples:x.examples,initial:n.kind==="MACHINE"?x.initial:undefined};
 }catch{return;}
}
export function combinations(domains:string[][]){
 let keys:string[][]=[[]];
 for(const values of domains){
  if(!values.length||values.length>128||keys.length*values.length>1024||new Set(values).size!==values.length)
   throw Error("Допустимо до 128 разных значений на поле и до 1024 комбинаций.");
  keys=keys.flatMap(key=>values.map(v=>[...key,v]));
 }
 return keys;
}
export function encode(s:Spec){
 const {fields,domains,initial,rows,examples}=s;
 return JSON.stringify(initial===undefined?{fields,domains,rows,examples}:{initial,states:domains[0],events:domains[1],rows,examples});
}
export function statement(n:Vertex){
 if(n.source==="Model"||n.kind==="NOTE"||n.kind==="FILE")return n.body;
 try{return JSON.parse(n.body).statement||n.body;}catch{return n.body;}
}
export function trace(frame:Frame){
 const {reverse,nodes}=indexGraph(frame);
 const rows=frame.nodes.filter(n=>n.kind==="REQUIREMENT"||n.kind==="TABLE"||n.kind==="MACHINE").map(n=>{
  const tests=(reverse.get(n.key)??[]).filter(e=>e.type==="verifies"&&!frame.stale[e.target]).map(e=>nodes.get(e.target)!);
  return {n,tests};
 });
 return rows;
}
function safe(text:string){
 return text.replace(/[\r\n]+/g," ").replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;")
  .replace(/[\\|*_#\[\]!`~]/g,c=>"\\"+c);
}
export function documentText(f:Frame,full:boolean){
 const {nodes}=indexGraph(f);
 const lines=["# "+(full?"Спецификация продукта":"Техническое задание"),"",f.project+" · v"+f.version+" · "+f.head,""];
 const included=f.nodes.filter(n=>full||n.source.endsWith("/requirements")||
  n.source==="Model"&&["GOAL","REQUIREMENT","CONSTRAINT","TABLE","MACHINE","SCREEN","DATA","TEST"].includes(n.kind));
 if(!included.length)throw Error("В этой версии ещё нет принятых требований.");
 for(const n of included.sort((a,b)=>a.source.localeCompare(b.source)||a.id.localeCompare(b.id))){
  lines.push("## "+safe(n.id)+" · "+safe(n.title),"",safe(n.source)+" · v"+n.version+" · "+safe(kinds[n.kind]??n.kind),
   f.stale[n.key]?"**Требует пересмотра** "+safe(f.stale[n.key].join(", ")):"","",n.sha,"");
  const s=n.source==="Model"?spec(n):undefined;
  if(s){
   if(s.initial)lines.push("Начальное состояние — "+safe(s.initial),"");
   lines.push("| "+s.fields.map(safe).join(" | ")+" | Результат |","|"+" --- |".repeat(s.fields.length+1));
   for(const row of s.rows)lines.push("| "+row.map(safe).join(" | ")+" |");
   lines.push("","Контрольные примеры","",...s.examples.map(r=>"- "+r.map(safe).join(" → ")));
  }else{
   lines.push(...(full?n.body:statement(n)).split(/\r?\n/).map((s:string)=>"    "+s));
  }
  lines.push("",...n.links.map(e=>"- "+(relations[e.type]??e.type)+" → "+safe(nodes.get(e.target)?.id??e.target)+" ("+safe(e.target)+")"),"");
 }
 lines.push("## Связи с проверками","",...trace(f).filter(r=>included.includes(r.n)).map(({n,tests})=>
  "- "+safe(n.id)+" → "+(tests.map(t=>safe(t.id)).join(", ")||"нет актуальной связи")),"");
 return lines.join("\n");
}
export function save(text:string,name:string){
 const url=URL.createObjectURL(new Blob([text],{type:"text/plain;charset=utf-8"}));
 const a=document.createElement("a");a.href=url;a.download=name;a.click();setTimeout(()=>URL.revokeObjectURL(url),2000);
}
