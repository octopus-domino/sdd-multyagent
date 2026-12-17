// Mirrored from practice/model-fields.json. Equality is enforced by formal.test.ts.
export const schema={
 "GOAL":{"actor":"Участник","outcome":"Цель","measure":"Показатель"},
 "REQUIREMENT":{"actor":"Участник","when":"Условие","action":"Действие","result":"Результат"},
 "CRITERION":{"given":"Дано","when":"Когда","then":"Тогда"},
 "CONSTRAINT":{"field":"Поле","operator":"Сравнение","value":"Значение","error":"Код ошибки"},
 "DECISION":{"context":"Контекст","choice":"Решение","reason":"Основание","impact":"Последствия"},
 "COMPONENT":{"system":"Система","responsibility":"Ответственность","boundary":"Граница"},
 "API":{"method":"Метод","path":"Путь","operation":"Операция","request":"Тип запроса","response":"Тип ответа","status":"Код успеха","access":"Доступ","description":"Описание"},
 "DATA":{"entity":"Сущность","field":"Поле","type":"Тип","required":"Обязательное","key":"Ключ"},
 "SCREEN":{"screen":"Экран","event":"Событие","next":"Следующий экран","result":"Результат"},
 "TEST":{"given":"Дано","when":"Когда","then":"Тогда"},
 "DELIVERY":{"unit":"Компонент","environment":"Среда","check":"Проверка","rollback":"Откат"},
 "OPERATION":{"signal":"Сигнал","action":"Действие","check":"Проверка","escalation":"Эскалация"},
 "TASK":{"action":"Действие","result":"Результат","dependency":"Зависимость","check":"Проверка"},
 "INTERFACE":{"operation":"Операция","input":"Вход","result":"Результат","errors":"Ошибки"},
 "IMPLEMENTATION":{"unit":"Компонент","responsibility":"Ответственность","check":"Проверка"},
 "REVIEW":{"subject":"Объект","observation":"Наблюдение","risk":"Риск","action":"Действие"}
};
import type {ArtifactDocument,ArtifactNode} from "./artifact-document.ts";
import type {Vertex} from "./product-network.ts";
export type Facts=Record<string,string>;
const aliases:Facts={ADR:"DECISION",ARCH_MODEL:"COMPONENT",SCENARIO:"TEST",CONTRACT_TEST:"TEST",AUTOTEST:"TEST",DEPLOYMENT:"DELIVERY",RUNBOOK:"OPERATION"};
export function fields(kind:string):Facts{
 const name=Object.hasOwn(aliases,kind)?aliases[kind]:kind;
 return Object.hasOwn(schema,name)?schema[name as keyof typeof schema]:{};
}
export const options:Record<string,string[]>={
 operator:["EQ","NE","LT","LE","GT","GE"],type:["string","integer","number","boolean"],key:["false","true"],required:["true","false"],
 access:["bearer","public"],method:["GET","POST","PUT","PATCH","DELETE"]
};
export function encodeFacts(kind:string,facts:Facts){
 return Object.entries(fields(kind)).map(([key,label])=>label+" · "+(facts[key]??"")).join("\n");
}
export function decode(kind:string,body:string):Facts|undefined{
 const keys=Object.keys(fields(kind));
 if(!keys.length)return;
 if(body.startsWith("MODEL/1 ")){
  try{
   const f=JSON.parse(body.slice(8));
   if(Object.keys(f).length===keys.length&&keys.every(k=>typeof f[k]==="string"))return f;
  }catch{/* Old notes can contain arbitrary prose. */}
  return;
 }
 const lines=body.split("\n");
 if(lines.length!==keys.length)return;
 const facts:Facts={};
 for(const [i,k] of keys.entries()){
  const start=fields(kind)[k]+" · ";
  if(!lines[i].startsWith(start))return;
  facts[k]=lines[i].slice(start.length);
 }
 return facts;
}
export function vertexFacts(n:Vertex){
 if(n.source==="Model")return decode(n.kind,n.body);
 if(n.kind==="FILE"||n.kind==="NOTE")return;
 try{return decode(n.kind,JSON.parse(n.body).statement);}catch{return;}
}
export function modelRows(doc:ArtifactDocument){
 const incoming=new Map<string,string[]>();
 for(const n of doc.nodes)for(const id of n.links){
  const list=incoming.get(id)??[];list.push(n.id);incoming.set(id,list);
 }
 return doc.nodes.map(n=>({n,parts:decode(n.kind,n.statement),incoming:incoming.get(n.id)??[]}));
}
export function affected(before:ArtifactDocument,after:ArtifactDocument,roots:string[]){
 const consumers=new Map<string,Set<string>>();
 for(const n of [...before.nodes,...after.nodes])for(const id of [...n.links,...(n.file?["FILE:"+n.file]:[])]){
  const list=consumers.get(id)??new Set<string>();list.add(n.id);consumers.set(id,list);
 }
 const seen=new Set(roots);
 for(const id of seen)for(const consumer of consumers.get(id)??[])seen.add(consumer);
 return [...seen].filter(k=>!roots.includes(k));
}
export function difference(a:ArtifactNode,b:ArtifactNode){
 const prior=decode(a.kind,a.statement),next=decode(b.kind,b.statement);
 if(!prior||!next||a.kind!==b.kind)return [];
 return Object.entries(fields(a.kind)).filter(([k])=>prior[k]!==next[k]).map(([k,label])=>({label,from:prior[k],to:next[k]}));
}

type Json=Record<string,unknown>;
function object(v:unknown):Json{return v&&typeof v==="object"&&!Array.isArray(v)?v as Json:{};}
function stable(v:unknown):string{
 if(Array.isArray(v))return "["+v.map(stable).join(",")+"]";
 if(v&&typeof v==="object")return "{"+Object.entries(v).sort(([a],[b])=>a<b?-1:a>b?1:0).map(([k,x])=>JSON.stringify(k)+":"+stable(x)).join(",")+"}";
 return JSON.stringify(v)??"";
}
/** Conservative comparison. Unclassified changes always go to a reviewer. */
export function apiChanges(before:string,after:string){
 const result:{area:string;change:string;review:boolean}[]=[];
 const add=(area:string,change:string,review=true)=>result.push({area,change,review});
 let left:Json,right:Json;
 try{left=object(JSON.parse(before));right=object(JSON.parse(after));}catch{add("OpenAPI","Невозможно сопоставить JSON");return result;}
 for(const [path,item] of Object.entries(object(left.paths))){
  const next=object(object(right.paths)[path]);
  for(const [key,value] of Object.entries(object(item))){
   const label=key.toUpperCase()+" "+path;
   if(!Object.hasOwn(next,key)){add(label,"Удалено");continue;}
   const prior=object(value),now=object(next[key]);
   if(stable(prior.security)!==stable(now.security))add(label,"Изменён доступ");
   if(stable(prior.operationId)!==stable(now.operationId))add(label,"Изменён operationId");
   if(stable(prior.requestBody)!==stable(now.requestBody)||stable(prior.parameters)!==stable(now.parameters))add(label,"Изменены входные параметры");
   for(const [status,response] of Object.entries(object(prior.responses))){
    if(!Object.hasOwn(object(now.responses),status))add(label,"Удалён ответ "+status);
    else if(stable(object(now.responses)[status])!==stable(response))add(label,"Изменён ответ "+status);
   }
  }
 }
 for(const [name,value] of Object.entries(object(object(left.components).schemas))){
  const next=object(object(right.components).schemas);
  if(!Object.hasOwn(next,name)){add(name,"Удалена схема");continue;}
  const a=object(value),b=object(next[name]);
  for(const [field,schema] of Object.entries(object(a.properties))){
   if(!Object.hasOwn(object(b.properties),field))add(name+"."+field,"Удалено поле");
   else if(stable(schema)!==stable(object(b.properties)[field]))add(name+"."+field,"Изменены тип или ограничения");
  }
  if(stable(a.required)!==stable(b.required))add(name,"Изменён набор обязательных полей");
 }
 if(stable(left)!==stable(right)&&!result.length)add("OpenAPI","Есть другие изменения. Проверьте совместимость вручную.");
 return result;
}

export function finiteRule(text:string){
 const match=/^RULE\/1 (TABLE|MACHINE) (\{.*\})$/.exec(text);
 if(!match)return;
 return {kind:match[1],body:match[2]};
}

function xml(value:string){return value.replaceAll("&","&amp;").replaceAll("<","&lt;").replaceAll(">","&gt;").replaceAll('"',"&quot;");}
/** DMN 1.3, a complete finite table with a UNIQUE hit policy. The FEEL variables are positional. */
export function decisionXml(title:string,labels:string[],rows:string[][]){
 const cells=(row:string[],i:number)=>row.map((v,j)=>{
  const tag=j<labels.length?"inputEntry":"outputEntry";
  return '<'+tag+' id="c_'+i+'_'+j+'"><text>'+xml(JSON.stringify(v))+'</text></'+tag+'>';
 }).join("");
 const inputs=labels.map((v,i)=>'<input id="i_'+i+'" label="'+xml(v)+'"><inputExpression id="e_'+i+'" typeRef="string"><text>value'+(i+1)+'</text></inputExpression></input>').join("");
 const variables=labels.map((v,i)=>'<inputData id="d_'+i+'" name="value'+(i+1)+'"><variable id="v_'+i+'" name="value'+(i+1)+'" typeRef="string"/></inputData>').join("");
 const requires=labels.map((_,i)=>'<informationRequirement id="r_'+i+'"><requiredInput href="#d_'+i+'"/></informationRequirement>').join("");
 return '<?xml version="1.0" encoding="UTF-8"?>\n<definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/" namespace="urn:sdd:product:model" id="model" name="Product">'+variables+
 '<decision id="rule" name="result" label="'+xml(title)+'"><variable id="resultVar" name="result" typeRef="string"/>'+requires+
 '<decisionTable id="table" hitPolicy="UNIQUE">'+inputs+'<output id="out" typeRef="string"/>'+
 rows.map((r,i)=>'<rule id="rule_'+i+'">'+cells(r,i)+'</rule>').join("")+'</decisionTable></decision></definitions>';
}

/** Links identify related objects, not a workflow order. Keep the author's task order. */
export function planRows(doc:ArtifactDocument,roles:Record<string,string>,stages:Record<string,string>,query=""){
 const term=query.trim().toLocaleLowerCase("ru");
 const names=new Map(doc.nodes.map(n=>[n.id,n.title]));
 return modelRows(doc).map(({n,parts},index)=>{
  const role=String(n.role??""),stage=String(n.artifactType??"");
  const owner=role==="qa"?"Тестировщик":Object.hasOwn(roles,role)?roles[role]:role||"Роль не указана";
  const area=Object.hasOwn(stages,stage)?stages[stage]:stage;
  const links=[...new Set(n.links)];
  return {n,parts,owner,area,links,index};
 }).filter(({n,owner,area,links})=>[n.id,n.title,n.statement,owner,area,n.role,n.artifactType,...links,...links.map(k=>names.get(k))]
   .some(v=>typeof v==="string"&&v.toLocaleLowerCase("ru").includes(term)));
}
export function planCoverage(rows:ReturnType<typeof planRows>){
 const map=new Map<string,typeof rows>();
 for(const row of rows)for(const id of row.links){
  const tasks=map.get(id)??[];
  tasks.push(row);map.set(id,tasks);
 }
 return [...map];
}
