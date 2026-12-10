import {defaultOperation,type Kind} from "./catalog.ts";
export const MAX_XML_BYTES=240000;
export const attributeKeys=["executorKind","roleKey","operationKey","operationRevision","instruction","inputMappings","outputMappings","outputName","connectionRef","settings","taskBinding"] as const;
export type TaskAttributes=Record<typeof attributeKeys[number],string>;
export const defaults=(kind:Kind):TaskAttributes=>({executorKind:kind,roleKey:"",operationKey:defaultOperation(kind),operationRevision:"1",instruction:"",inputMappings:"[]",outputMappings:"",outputName:"",connectionRef:"",settings:"{}",taskBinding:kind==="SERVICE"?"EXISTING":"EXISTING"});
export function checkXmlText(xml:string):void{
 if(new TextEncoder().encode(xml).length>MAX_XML_BYTES)throw Error("Схема превышает 240 КБ.");
 if(/<!DOCTYPE|<!ENTITY/i.test(xml))throw Error("DTD и внешние сущности запрещены.");
 if(!xml.trim())throw Error("Пустая схема.");
}
export function filename(name:string):string{return (name.trim().replace(/[^\p{L}\p{N}_.-]+/gu,"-").slice(0,100)||"process")+".bpmn";}
export function storageKey(id:string):string{return "sdd-bpmn-synthetic-preview-v1:"+id;}

/** Authoring preview is never an executable Flowable deployment definition. */
export function nonExecutableXml(xml:string):string{
 checkXmlText(xml);
 const doc=new DOMParser().parseFromString(xml,"application/xml");
 if(doc.querySelector("parsererror"))throw Error("Некорректный BPMN XML.");
 const ns="http://www.omg.org/spec/BPMN/20100524/MODEL";
 if(doc.documentElement.namespaceURI!==ns||doc.documentElement.localName!=="definitions")throw Error("Ожидается BPMN 2.0 definitions.");
 for(const process of Array.from(doc.getElementsByTagNameNS(ns,"process")))process.setAttribute("isExecutable","false");
 return '<?xml version="1.0" encoding="UTF-8"?>\n'+new XMLSerializer().serializeToString(doc.documentElement);
}
