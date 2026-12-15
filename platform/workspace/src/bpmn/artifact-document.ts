/** Non-executing view of both draft and validated typed artifacts. Keep unknown fields intact. */
export type ArtifactNode={id:string;kind:string;title:string;statement:string;links:string[];operationId?:string;file?:string;[key:string]:unknown};
export type ArtifactDocument={schemaVersion:string;stepId:string;title:string;summary:string;nodes:ArtifactNode[];files:Record<string,string>;apiChange:string;[key:string]:unknown};
export function parseArtifact(raw:string):ArtifactDocument|null{
 try{
  const x=JSON.parse(raw);
  if(!x||x.schemaVersion!=="1.0"||typeof x.stepId!=="string"||typeof x.title!=="string"||typeof x.summary!=="string"||typeof x.apiChange!=="string"||!Array.isArray(x.nodes)||!x.files||typeof x.files!=="object"||Array.isArray(x.files))return null;
  if(Object.values(x.files).some(v=>typeof v!=="string"))return null;
  const ids=new Set<string>();
  for(const n of x.nodes){
   if(!n||typeof n.id!=="string"||ids.has(n.id)||typeof n.kind!=="string"||typeof n.title!=="string"||typeof n.statement!=="string"||!Array.isArray(n.links)||n.links.some((v:unknown)=>typeof v!=="string"))return null;
   ids.add(n.id);
  }
  return x;
 }catch{return null;}
}
export function requirementGroups(doc:ArtifactDocument){
 const requirements=doc.nodes.filter(n=>n.kind==="REQUIREMENT");
 const criteria=doc.nodes.filter(n=>n.kind==="CRITERION");
 return {groups:requirements.map(requirement=>({requirement,criteria:criteria.filter(c=>c.links.includes(requirement.id))})),
  remaining:doc.nodes.filter(n=>n.kind!=="REQUIREMENT"&&(n.kind!=="CRITERION"||!requirements.some(r=>n.links.includes(r.id))))};
}
export function changeNode(doc:ArtifactDocument,id:string,patch:Partial<Pick<ArtifactNode,"title"|"statement"|"links">>):ArtifactDocument{
 return {...doc,nodes:doc.nodes.map(n=>n.id===id?{...n,...patch}:n)};
}
function newId(prefix:string,nodes:ArtifactNode[]){let i=1;while(nodes.some(n=>n.id===prefix+"_"+String(i).padStart(3,"0")))i++;return prefix+"_"+String(i).padStart(3,"0");}
export function addRequirement(doc:ArtifactDocument):ArtifactDocument{
 const id=newId("REQ",doc.nodes);
 return {...doc,nodes:[...doc.nodes,{id,kind:"REQUIREMENT",title:"",statement:"",links:[]},{id:newId("AC",doc.nodes),kind:"CRITERION",title:"",statement:"",links:[id]}]};
}
export function addCriterion(doc:ArtifactDocument,id:string):ArtifactDocument{
 return {...doc,nodes:[...doc.nodes,{id:newId("AC",doc.nodes),kind:"CRITERION",title:"",statement:"",links:[id]}]};
}
export function artifactIssue(doc:ArtifactDocument):string{
 if(!doc.title.trim()||!doc.summary.trim()||doc.nodes.some(n=>!n.title.trim()||!n.statement.trim()))return "Заполните название, описание и формулировки.";
 if(doc.stepId==="requirements"){
  const {groups,remaining}=requirementGroups(doc);
  if(!groups.length||groups.some(g=>!g.criteria.length)||remaining.length)return "Каждое требование должно иметь критерий, а критерии — ссылку на существующее требование.";
  if(doc.nodes.filter(n=>n.kind==="CRITERION").some(n=>n.links.some(id=>!groups.some(g=>g.requirement.id===id))))return "Критерии содержат неизвестные ссылки.";
 }
 return "";
}

export type Remark={target:string;text:string};
export type RemarkEnvelope={schemaVersion:"sdd-review-1";remarks:Remark[];baseSha256?:string;role?:string;actor?:string};
export function parseRemarks(raw:string):RemarkEnvelope|null{
 try{
  const x=JSON.parse(raw);
  if(!x||x.schemaVersion!=="sdd-review-1"||!Array.isArray(x.remarks)||!x.remarks.length||
     x.remarks.some((r:Remark)=>!r||typeof r.target!=="string"||typeof r.text!=="string"))return null;
  return x;
 }catch{return null;}
}
export function remarkFeedback(rows:Remark[]):string{
 return JSON.stringify({schemaVersion:"sdd-review-1",remarks:rows});
}
export function validFeedback(raw:string,doc:ArtifactDocument|null):boolean{
 if(!raw.trim()||raw.length>5600)return false;
 const env=parseRemarks(raw);
 if(!env)return !raw.trimStart().startsWith('{"schemaVersion":"sdd-review-1"');
 const targets=new Set(["DOCUMENT",...(doc?.nodes.map(n=>n.id)??[]),...Object.keys(doc?.files??{}).map(f=>"FILE:"+f)]);
 return env.remarks.length<=20&&new Set(env.remarks.map(r=>r.target)).size===env.remarks.length&&
  env.remarks.every(r=>targets.has(r.target)&&!!r.text.trim()&&r.text.trim().length<=2000);
}
function sorted(v:unknown):unknown{
 if(Array.isArray(v))return v.map(sorted);
 if(v!==null&&typeof v==="object")return Object.fromEntries(Object.entries(v).sort(([a],[b])=>a.localeCompare(b)).map(([k,x])=>[k,sorted(x)]));
 return v;
}
const equal=(a:unknown,b:unknown)=>JSON.stringify(sorted(a))===JSON.stringify(sorted(b));
export type ArtifactChange={target:string;title:string;kind:"ADDED"|"CHANGED"|"REMOVED";before:unknown;after:unknown};
export function documentDiff(before:ArtifactDocument,after:ArtifactDocument):ArtifactChange[]{
 if(before.stepId!==after.stepId)return [];
 const out:ArtifactChange[]=[];
 for(const key of ["title","summary","apiChange"] as const)if(!equal(before[key],after[key]))
  out.push({target:"DOCUMENT:"+key,title:({title:"Название",summary:"Описание и вопросы",apiChange:"Изменение API"})[key],kind:"CHANGED",before:before[key],after:after[key]});
 const old=new Map(before.nodes.map(n=>[n.id,n])),next=new Map(after.nodes.map(n=>[n.id,n]));
 for(const id of new Set([...old.keys(),...next.keys()])){
  const a=old.get(id),b=next.get(id);
  if(!equal(a,b))out.push({target:id,title:b?.title??a?.title??id,kind:!a?"ADDED":!b?"REMOVED":"CHANGED",before:a,after:b});
 }
 for(const file of new Set([...Object.keys(before.files),...Object.keys(after.files)])){
  const a=before.files[file],b=after.files[file];
  if(a!==b)out.push({target:"FILE:"+file,title:file,kind:a===undefined?"ADDED":b===undefined?"REMOVED":"CHANGED",before:a,after:b});
 }
 return out;
}


/** Keep generated IDs local to the artifact's type, rather than reusing a generic REVIEW_001. */
const kindByStep:Record<string,string>={"architecture":"ADR","architecture-model":"ARCH_MODEL","api":"INTERFACE","test-plan":"SCENARIO",
 "contract-tests":"CONTRACT_TEST","implementation-plan":"TASK","code":"IMPLEMENTATION","automated-tests":"AUTOTEST",
 "quality-review":"REVIEW","developer-review":"REVIEW","architecture-review":"REVIEW","pr-review":"REVIEW",
 "deployment":"DEPLOYMENT","runbook":"RUNBOOK","release-review":"REVIEW"};
export function addTypedNode(doc:ArtifactDocument):ArtifactDocument{
 if(doc.stepId==="requirements")return addRequirement(doc);
 const kind=doc.stepId==="api"&&doc.apiChange==="NONE"?"REVIEW":kindByStep[doc.stepId];
 if(!kind||doc.nodes.length>=128)return doc;
 const prefix=doc.stepId.replaceAll("-","_").toUpperCase();
 const node:ArtifactNode={id:newId(prefix,doc.nodes),kind,title:"",statement:"",links:[]};
 if(kind==="INTERFACE")node.operationId="";
 if(["ARCH_MODEL","IMPLEMENTATION","AUTOTEST","DEPLOYMENT"].includes(kind))node.file=kind==="ARCH_MODEL"?"architecture-model.json":"";
 if(kind==="TASK"){node.role="";node.artifactType="";}
 return {...doc,nodes:[...doc.nodes,node]};
}
export function editNodeFields(doc:ArtifactDocument,id:string,patch:Partial<Pick<ArtifactNode,"title"|"statement"|"links"|"operationId"|"file"|"role"|"artifactType">>):ArtifactDocument{
 return {...doc,nodes:doc.nodes.map(n=>n.id===id?{...n,...patch}:n)};
}
export type HumanEditRef={schemaVersion:"sdd-human-edit-1";baseSha256:string;artifactSha256:string;role:string;actor:string;note:string};
export function parseHumanEditRef(raw:unknown):HumanEditRef|null{
 if(typeof raw!=="string")return null;
 try{
  const x=JSON.parse(raw);
  if(!x||x.schemaVersion!=="sdd-human-edit-1"||typeof x.role!=="string"||typeof x.actor!=="string"||typeof x.note!=="string"||
   !/^[a-f0-9]{64}$/.test(x.baseSha256)||!/^[a-f0-9]{64}$/.test(x.artifactSha256))return null;
  return x;
 }catch{return null;}
}
// A task has one acceptance stage. Multiple tasks may map to the same stage.
export const planOwners:Readonly<Record<string,string>>={
 architecture:"architect","architecture-model":"architect",api:"architect","test-plan":"qa",
 "contract-tests":"sdet",code:"developer","automated-tests":"sdet","quality-review":"qa",
 "developer-review":"developer","architecture-review":"architect","pr-review":"lead",
 deployment:"devops",runbook:"operations","release-review":"lead"
};
export function reviewEditIssue(doc:ArtifactDocument,raw:string):string{
 const issue=artifactIssue(doc);
 if(issue)return issue;
 if(doc.title.length>200||doc.summary.length>3000||doc.nodes.length>128||doc.nodes.some(n=>n.title.length>200||n.statement.length>96000||
   n.links.length>20||new Set(n.links).size!==n.links.length||n.links.some(id=>!/^[A-Z][A-Z0-9_]{2,63}$/.test(id))))
  return "Проверьте длину формулировок, число пунктов и формат ссылок (ID заглавными латинскими буквами).";
 if(doc.nodes.some(n=>n.kind==="INTERFACE"&&(!n.operationId||!/^[A-Za-z][A-Za-z0-9_]{0,127}$/.test(n.operationId))))
  return "Заполните корректный operationId для интерфейса.";
 if(doc.nodes.some(n=>["ARCH_MODEL","IMPLEMENTATION","AUTOTEST","DEPLOYMENT"].includes(n.kind)&&(!n.file||!Object.hasOwn(doc.files,n.file))))
  return "Для инженерного объекта укажите существующий файл артефакта.";
 if(doc.nodes.some(n=>n.kind==="TASK"&&(!n.role||!n.artifactType)))return "Укажите роль и тип результата для каждой задачи.";
 if(doc.stepId==="implementation-plan"){
  if(!doc.nodes.length)return "Добавьте хотя бы одну работу.";
  if(doc.nodes.some(n=>n.kind!=="TASK"||!Object.hasOwn(planOwners,String(n.artifactType))||planOwners[String(n.artifactType)]!==n.role))
   return "Проверьте этап приёмки и роль исполнителя каждой работы.";
 }
 if(Object.keys(doc.files).length>64||Object.values(doc.files).some(s=>!s.trim()||s.length>96000))return "Заполните содержимое файлов в пределах допустимого размера.";
 for(const [name,text] of Object.entries(doc.files)){
  if(["code","automated-tests"].includes(doc.stepId)&&new TextEncoder().encode(text).length>32768)
   return "Sandbox принимает исходники до 32 КиБ каждый. Разделите файл "+name+".";
  if(name.toLowerCase().endsWith(".json"))try{JSON.parse(text);}catch{return "Проверьте синтаксис JSON в файле "+name;}
 }
 if(raw.length>96000)
  return "Новая редакция превышает транспортный предел текущего пилота (96 000 символов). Ничего не обрезано.";
 return "";
}

/** JSON Schema length counts Unicode code points. Array position is not the display order. */
export function oversizedStatements(doc:ArtifactDocument){
 return doc.nodes.flatMap((node,index)=>{
  const size=Array.from(node.statement).length;
  return size<=1500?[]:[{index,size,id:node.id,title:node.title,
   text:"Сократи только statement пункта "+node.id+" до 1300 символов. Сохрани ID, условия, ограничения, ссылки и смысл. Не меняй остальные пункты."}];
 });
}
