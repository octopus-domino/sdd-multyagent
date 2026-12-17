import type {Detail,Work} from "./runtime-api";

type ResponseRow={id:string;target:string;observation:string;recommendation?:string;status:string;rationale:string;changes?:string[]};
type Report={importedFrom?:string;kept?:Record<string,string>;pagesPerCall?:number;taskKey:string;rows:ResponseRow[];allowedFullRewrite?:string[];deltaBytes:number;fullBytes:number;partial?:boolean};
type Meta={artifactSha256?:string;artifactType?:string;inference?:{rework?:Report}};

export function reworkHistory(detail:Detail){
 const meta=(w:Work)=>w.result._sdd as Meta|undefined;
 const usage=detail.passport?.usage??[];
 const checks=new Map<string,string>();
 return [...detail.work].reverse().flatMap(w=>{
  const m=meta(w);
  if(w.state!=="COMPLETE"||!m?.artifactType||!m.artifactSha256)return [];
  const key=m.artifactType+"|"+m.artifactSha256;
  if(w.operation==="artifact.validate"&&!checks.has(key))checks.set(key,String(w.result.verdict??""));
  const r=m.inference?.rework;
  if(!r?.rows?.length)return [];
  const calls=usage.filter(u=>r.taskKey&&u.taskKey===r.taskKey);
  const measured=calls.filter(u=>typeof u.output==="number");
  const incomplete=calls.some(u=>u.output==null||u.unconfirmed);
  const output=measured.length?measured.reduce((sum,u)=>sum+(u.output??0),0):null;
  const estimate=r.partial||!r.fullBytes||!r.deltaBytes?null:Math.round((r.fullBytes-r.deltaBytes)/4);
  return [{...r,id:w.taskId,stage:m.artifactType,sha:m.artifactSha256,verdict:checks.get(key),output,incomplete,estimate}];
 });
}
