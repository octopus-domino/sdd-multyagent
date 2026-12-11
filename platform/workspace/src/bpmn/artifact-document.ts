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
