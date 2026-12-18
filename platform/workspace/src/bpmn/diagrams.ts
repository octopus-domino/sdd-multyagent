import {vertexFacts} from "./formal.ts";
import {checkXmlText,nonExecutableXml,MAX_XML_BYTES} from "./editor-utils.ts";
import type {Frame,Patch,Vertex,Note} from "./product-network.ts";

export type Mode="C4"|"ER"|"BPMN";
export const modes:Mode[]=["BPMN","C4","ER"];
export const origin="http://127.0.0.1:5182";
const prefix="SDD-DIAGRAM/1 ";
export function diagramMode(body:string){
 return modes.find(m=>body.startsWith(prefix+m+"\n"));
}
export function normalize(mode:Mode,xml:string){
 if(mode==="BPMN")return nonExecutableXml(xml);
 checkXmlText(xml);
 const doc=new DOMParser().parseFromString(xml,"application/xml");
 if(doc.querySelector("parsererror")||!["mxfile","mxGraphModel"].includes(doc.documentElement.nodeName))
  throw Error("Ожидается XML draw.io.");
 return xml;
}
export async function pack(mode:Mode,xml:string){
 checkXmlText(xml);
 const bytes=new Uint8Array(await new Response(new Blob([xml]).stream().pipeThrough(new CompressionStream("gzip"))).arrayBuffer());
 if(bytes.length>23960)throw Error("Схема слишком велика для заметки. Скачайте файл и разделите схему на части.");
 return prefix+mode+"\n"+btoa(String.fromCharCode(...bytes));
}
export async function unpack(body:string){
 const mode=diagramMode(body);
 if(!mode||body.length>32000)throw Error("Неизвестный формат схемы.");
 const bytes=Uint8Array.from(atob(body.split("\n")[1]),c=>c.charCodeAt(0));
 const reader=new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip")).getReader();
 const out=new Uint8Array(MAX_XML_BYTES);
 let offset=0;
 for(;;){
  const next=await reader.read();
  if(next.done)break;
  if(offset+next.value.length>out.length){await reader.cancel();throw Error("Схема превышает 240 КБ.");}
  out.set(next.value,offset);offset+=next.value.length;
 }
 return new TextDecoder("utf-8",{fatal:true}).decode(out.subarray(0,offset));
}
export function proposal(f:Frame,mode:Mode,title:string,body:string,keys:string[],old?:Vertex,changes:Note[]=[],diagramId?:string):Patch{
 if(!title.trim()||title.trim().length>200)throw Error("Укажите название до 200 символов.");
 if(!body.startsWith(prefix+mode+"\n")||body.length>32000)throw Error("Проверьте размер и тип схемы.");
 if(old&&(old.kind!=="NOTE"||diagramMode(old.body)!==mode||!f.nodes.some(n=>n.key===old.key&&n.sha===old.sha)))
  throw Error("Схема изменилась. Обновите версию проекта.");
 const links=[...new Set(keys)].map(target=>({type:"documents",target}));
 const added=new Set(changes.map(n=>"note:"+n.id));
 const id=old?.id??diagramId??mode+"-"+crypto.randomUUID();
 if(added.size!==changes.length||added.has("note:"+id)||!old&&f.nodes.some(n=>n.key==="note:"+id))throw Error("Конфликт идентификаторов схемы.");
 if(links.length>100||links.some(e=>!added.has(e.target)&&!f.nodes.some(n=>n.key===e.target)||e.target===old?.key||e.target.length>100))
  throw Error("Выберите до 100 доступных объектов.");
 return {base:f.head,project:f.project,paths:[],ref:"diagram/"+mode,notes:[{
  id,title:title.trim(),file:old?.file??"",body,share:false,links
 },...changes]};
}
const esc=(v:string)=>v.replace(/[&<>"']/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&apos;"}[c]!)).replaceAll("\n","&#10;");
export function seed(mode:Mode,f:Frame){
 if(mode==="BPMN")return {xml:"",keys:[] as string[]};
 const groups=new Map<string,Vertex[]>();
 for(const n of f.nodes){
  if(f.stale[n.key]||n.key.length>100)continue;
  const name=mode==="ER"?n.kind==="DATA"&&vertexFacts(n)?.entity:["COMPONENT","ARCH_MODEL"].includes(n.kind)&&n.key;
  if(!name)continue;
  if(!groups.has(name))groups.set(name,[]);
  groups.get(name)!.push(n);
 }
 const keys:string[]=[],ids=new Map<string,string>(),cells:string[]=[],edges=new Set<string>();
 let i=0,y=40,height=0;
 for(const [name,list] of groups){
  if(list.length+keys.length>100)continue;
  const id="g"+i,x=40+i%3*320;
  if(i&&i%3===0){y+=height+80;height=0;}
  i++;
  for(const n of list){ids.set(n.key,id);keys.push(n.key);}
  const n=list[0],facts=vertexFacts(n);
  if(mode==="C4"){
   const label=n.title+"\n[Component]"+(facts?"\n"+facts.system+" · "+facts.responsibility+"\n"+facts.boundary:"");
   cells.push(`<object id="${id}" label="${esc(label)}" c4Name="${esc(n.title)}" c4Type="Component" sddKey="${esc(n.key)}"><mxCell vertex="1" parent="1" style="rounded=1;whiteSpace=wrap;html=0;fillColor=#85BBF0;strokeColor=#5D82A8;fontSize=14;"><mxGeometry x="${x}" y="${y}" width="250" height="140" as="geometry"/></mxCell></object>`);
   height=140;
  }else{
   const h=36+list.length*32; height=Math.max(height,h);
   cells.push(`<mxCell id="${id}" value="${esc(name)}" vertex="1" parent="1" style="swimlane;childLayout=stackLayout;horizontalStack=0;resizeParent=1;resizeLast=0;startSize=36;fillColor=#135a6e;fontColor=#ffffff;fontStyle=1;strokeColor=#135a6e;"><mxGeometry x="${x}" y="${y}" width="250" height="${h}" as="geometry"/></mxCell>`);
   list.forEach((v,j)=>{
    ids.set(v.key,id+"r"+j);
    const a=vertexFacts(v)!;
    const label=(a.key==="true"?"PK  ":"")+a.field+" : "+a.type+(a.required==="true"?"  ∗":"");
    cells.push(`<object id="${id}r${j}" sddKey="${esc(v.key)}" label="${esc(label)}"><mxCell parent="${id}" vertex="1" style="html=0;align=left;spacingLeft=10;fillColor=#f1f8fa;strokeColor=#cadae0;connectable=1;"><mxGeometry y="${36+32*j}" width="250" height="32" as="geometry"/></mxCell></object>`);
   });
  }
 }
 for(let j=0;j<cells.length;j++){
  const key=keys.find(k=>cells[j].includes('sddKey="'+esc(k)+'"'));
  if(!key)continue;
  const links=f.nodes.find(n=>n.key===key)!.links.filter(e=>ids.has(e.target));
  cells[j]=cells[j].replace("<object ",()=>'<object sddLinks="'+esc(JSON.stringify(links))+'" ');
 }
 for(const v of f.nodes){
  const source=ids.get(v.key);
  if(!source)continue;
  for(const link of v.links){
   const target=ids.get(link.target),key=source+"/"+target+"/"+link.type;
   if(!target||target===source||edges.has(key))continue;
   edges.add(key);
   cells.push(`<mxCell id="e${edges.size}" edge="1" parent="1" source="${source}" target="${target}" value="${esc(link.type)}" style="edgeStyle=orthogonalEdgeStyle;rounded=1;endArrow=open;dashed=1;"><mxGeometry relative="1" as="geometry"/></mxCell>`);
  }
 }
 return {xml:'<mxGraphModel><root><mxCell id="0"/><mxCell id="1" parent="0"/>'+cells.join("")+'</root></mxGraphModel>',keys};
}

// Older draw.io archives can contain URI-encoded raw DEFLATE pages.
export async function expandPage(xml:string){
 const doc=new DOMParser().parseFromString(normalize("C4",xml),"application/xml");
 const pages=doc.getElementsByTagName("diagram");
 if(pages.length!==1||pages[0].firstElementChild)return xml;
 const compressed=Uint8Array.from(atob(pages[0].textContent?.trim()??""),ch=>ch.charCodeAt(0));
 const reader=new Blob([compressed]).stream().pipeThrough(new DecompressionStream("deflate-raw")).getReader();
 let encoded="";
 for(;;){
  const next=await reader.read();
  if(next.done)break;
  if(encoded.length+next.value.length>MAX_XML_BYTES*3){await reader.cancel();throw Error("Схема превышает 240 КБ.");}
  encoded+=new TextDecoder().decode(next.value);
 }
 const model=new DOMParser().parseFromString(normalize("ER",decodeURIComponent(encoded)),"application/xml");
 if(model.documentElement.nodeName!=="mxGraphModel")throw Error("Неверная страница draw.io.");
 pages[0].replaceChildren(doc.importNode(model.documentElement,true));
 doc.documentElement.setAttribute("compressed","false");
 return normalize("C4",new XMLSerializer().serializeToString(doc));
}

// Add a native, editable draw.io shape without replacing any pre-existing IDs or geometry.
export function insertShape(xml:string,mode:"C4"|"ER",values:FormData,binding?:string){
 const doc=new DOMParser().parseFromString(normalize(mode,xml),"application/xml");
 const pages=doc.getElementsByTagName("root");
 if(pages.length!==1)throw Error("Для добавления нужна одна страница draw.io.");
 const root=pages[0];
 const get=(name:string)=>String(values.get(name)??"").trim();
 const layer=Array.from(root.children).find(c=>c.getAttribute("parent")==="0")?.getAttribute("id");
 if(!layer)throw Error("В рисунке отсутствует базовый слой.");
 const id="obj-"+crypto.randomUUID();
 const append=(parent:Element,name:string,attrs:Record<string,string>)=>{
  const e=doc.createElement(name);
  for(const [key,value] of Object.entries(attrs))e.setAttribute(key,value);
  parent.appendChild(e);return e;
 };
 const bottom=Array.from(root.children).reduce((max,c)=>{
  const g=c.querySelector("mxGeometry");
  const y=Number(g?.getAttribute("y")??0)+Number(g?.getAttribute("height")??0);
  return Number.isFinite(y)?Math.max(max,y):max;
 },0);
 const geometry={as:"geometry",x:"40",y:String(bottom+60),width:"280"};
 if(mode==="C4"){
  const title=get("title"),system=get("system"),responsibility=get("responsibility"),boundary=get("boundary");
  if(!title||!system||!responsibility||!boundary||!binding&&system.includes(" · "))throw Error("Заполните все поля. Разделитель « · » зарезервирован для названия системы.");
  const item=append(root,"object",{id,c4Name:title,c4Type:"Component",label:[title,"[Component]",system+" · "+responsibility,boundary].join("\n")});
  if(binding)item.setAttribute("sddKey",binding);
  const cell=append(item,"mxCell",{vertex:"1",parent:layer,style:"rounded=1;whiteSpace=wrap;html=0;fillColor=#85BBF0;strokeColor=#5D82A8;"});
  append(cell,"mxGeometry",{...geometry,height:"140"});
 }else{
  const entity=get("entity"),field=get("field");
  if(![entity,field].every(s=>/^[A-Za-z][A-Za-z0-9_]{0,47}$/.test(s)))throw Error("Для сущности и поля используйте латинские буквы, цифры и _ . Начните с буквы.");
  const tables=Array.from(root.children).filter(e=>e.getAttribute("value")===entity&&e.getAttribute("style")?.includes("swimlane"));
  if(tables.length>1)throw Error("На странице несколько таблиц с таким именем.");
  let table=tables[0];
  if(!table){
   table=append(root,"mxCell",{id:id+"-table",value:entity,vertex:"1",parent:layer,style:"swimlane;childLayout=stackLayout;horizontalStack=0;resizeParent=1;startSize=36;fillColor=#135a6e;fontColor=#ffffff;"});
   append(table,"mxGeometry",{...geometry,height:"36"});
  }
  const box=table.querySelector("mxGeometry"),parent=table.getAttribute("id");
  if(!box||!parent)throw Error("У таблицы нет размеров или ID.");
  const y=Number(box.getAttribute("height")??36);
  box.setAttribute("height",String(y+32));
  const label=(get("key")?"PK  ":"")+field+" : "+get("type")+(get("key")||get("required")?"  ∗":"");
  const item=append(root,"object",{id,label});
  if(binding)item.setAttribute("sddKey",binding);
  const cell=append(item,"mxCell",{vertex:"1",parent,style:"html=0;align=left;spacingLeft=10;fillColor=#f1f8fa;connectable=1;"});
  append(cell,"mxGeometry",{as:"geometry",y:String(y),height:"32",width:box.getAttribute("width")??"280"});
 }
 return normalize(mode,new XMLSerializer().serializeToString(doc));
}

// Pull only the selected slice of the graph. The original drawing remains intact on any failure.
export function includeSelected(xml:string,mode:"C4"|"ER",f:Frame,keys:string[]){
 const doc=new DOMParser().parseFromString(xml,"application/xml");
 const visible=new Set(Array.from(doc.querySelectorAll("[sddKey]"),s=>s.getAttribute("sddKey")));
 for(const n of f.nodes)if(visible.has(n.key)&&n.source==="Model"&&n.id.startsWith("sync-"))
  for(const e of n.links)if(e.type==="documents")visible.add(e.target);
 for(const n of f.nodes){
  if(!keys.includes(n.key)||visible.has(n.key)||f.stale[n.key])continue;
  if(mode==="C4"?!["COMPONENT","ARCH_MODEL"].includes(n.kind):n.kind!=="DATA")continue;
  const facts=vertexFacts(n);
  if(!facts)continue;
  const values=new FormData();
  values.set("title",n.title);
  for(const [name,value] of Object.entries(facts)){
   if(["key","required"].includes(name)&&value!=="true")continue;
   values.set(name,value);
  }
  xml=insertShape(xml,mode,values,n.key);
 }
 return xml;
}
