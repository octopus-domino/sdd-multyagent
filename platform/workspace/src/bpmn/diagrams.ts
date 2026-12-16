import {vertexFacts} from "./formal.ts";
import {checkXmlText,nonExecutableXml,MAX_XML_BYTES} from "./editor-utils.ts";
import type {Frame,Patch,Vertex} from "./product-network.ts";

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
export function proposal(f:Frame,mode:Mode,title:string,body:string,keys:string[],old?:Vertex):Patch{
 if(!title.trim()||title.trim().length>200)throw Error("Укажите название до 200 символов.");
 if(!body.startsWith(prefix+mode+"\n")||body.length>32000)throw Error("Проверьте размер и тип схемы.");
 if(old&&(old.kind!=="NOTE"||diagramMode(old.body)!==mode||!f.nodes.some(n=>n.key===old.key&&n.sha===old.sha)))
  throw Error("Схема изменилась. Обновите версию проекта.");
 const links=[...new Set(keys)].map(target=>({type:"documents",target}));
 if(links.length>100||links.some(e=>!f.nodes.some(n=>n.key===e.target)||e.target===old?.key||e.target.length>100))
  throw Error("Выберите до 100 доступных объектов.");
 return {base:f.head,project:f.project,paths:[],ref:"diagram/"+mode,notes:[{
  id:old?.id??mode+"-"+crypto.randomUUID(),title:title.trim(),file:old?.file??"",body,share:false,links
 }]};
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
   const label=n.title+"\n[Component]"+(facts?"\n"+facts.system+" · "+facts.responsibility:"");
   cells.push(`<object id="${id}" label="${esc(label)}" c4Name="${esc(n.title)}" c4Type="Component" sddKey="${esc(n.key)}"><mxCell vertex="1" parent="1" style="rounded=1;whiteSpace=wrap;html=0;fillColor=#85BBF0;strokeColor=#5D82A8;fontSize=14;"><mxGeometry x="${x}" y="${y}" width="250" height="140" as="geometry"/></mxCell></object>`);
   height=140;
  }else{
   const h=36+list.length*32; height=Math.max(height,h);
   cells.push(`<mxCell id="${id}" value="${esc(name)}" vertex="1" parent="1" style="swimlane;childLayout=stackLayout;horizontalStack=0;resizeParent=1;resizeLast=0;startSize=36;fillColor=#135a6e;fontColor=#ffffff;fontStyle=1;strokeColor=#135a6e;"><mxGeometry x="${x}" y="${y}" width="250" height="${h}" as="geometry"/></mxCell>`);
   list.forEach((v,j)=>{
    const a=vertexFacts(v)!;
    const label=(a.key==="true"?"PK  ":"")+a.field+" : "+a.type+(a.required==="true"?"  ∗":"");
    cells.push(`<object id="${id}r${j}" sddKey="${esc(v.key)}" label="${esc(label)}"><mxCell parent="${id}" vertex="1" style="html=0;align=left;spacingLeft=10;fillColor=#f1f8fa;strokeColor=#cadae0;connectable=1;"><mxGeometry y="${36+32*j}" width="250" height="32" as="geometry"/></mxCell></object>`);
   });
  }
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
