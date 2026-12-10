import manifest from "../../../../architecture/bpmn/catalog.json";
export type Template={id:string;name:string;description:string;category:string;status:string;children:string[];tasks:number;roles:string[];revision:number;xml:string};
const raw=import.meta.glob("../../../../architecture/bpmn/*.bpmn",{query:"?raw",import:"default",eager:true}) as Record<string,string>;
const xmlById=Object.fromEntries(Object.entries(raw).map(([p,xml])=>[p.split("/").pop()!.replace(".bpmn",""),xml]));
export const templates:Template[]=manifest.map(item=>{const xml=xmlById[item.id];if(!xml)throw Error("Missing template "+item.id);return {...item,xml};});
export const templateNames:Record<string,string>=Object.fromEntries(templates.map(t=>[t.id,t.name]));
export function templateById(id:string){const t=templates.find(x=>x.id===id);if(!t)throw Error("Не найден шаблон "+id);return t;}
export function packageIds(id:string){const ids:string[]=[];const visiting=new Set<string>();function visit(key:string){if(visiting.has(key))throw Error("Цикл в библиотеке шаблонов");if(ids.includes(key))return;visiting.add(key);ids.push(key);templateById(key).children.forEach(visit);visiting.delete(key);}visit(id);return ids;}
