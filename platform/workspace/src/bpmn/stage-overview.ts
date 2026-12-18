import type {Route,RouteStep,StageSnapshot,Usage,Work} from "./runtime-api.ts";
import {choice} from "./decisions.ts";

export function totals(rows:Usage[]){
 return rows.reduce((a,r)=>{
  a.calls+=r.calls;
  a.input+=r.input??0;a.output+=r.output??0;a.cached+=r.cached??0;
  if(r.input==null||r.output==null)a.missing+=r.calls;
  return a;
 },{calls:0,input:0,output:0,cached:0,missing:0});
}
export type StageRow={id:string;step?:RouteStep;work:Work[];usage:Usage[];ms?:number};
export function stageView(route:Route|undefined,stage:string,d?:StageSnapshot){
 const steps=new Map(route?.steps.map(s=>[s.id,s]));
 const rows=new Map<string,StageRow>();
 const taskRows=new Map<string,StageRow>();
 const observations=new Map(d?.observations?.map(o=>[o.taskId,o]));
 const ledger=new Map(d?.observations?.map(o=>[o.taskKey,o.taskId]));
 const add=(id:string,step?:RouteStep)=>{
  const row:StageRow={id,step,work:[],usage:[]};
  rows.set(id,row);return row;
 };
 for(const step of steps.values())if((step.artifactType||"")===stage&&step.operation)add(step.id,step);
 let start=Infinity,end=-Infinity,timed=0;
 const work:Work[]=[];
 for(const w of d?.work??[]){
  const step=steps.get(w.activityId);
  const meta=w.result?._sdd as {artifactType?:string}|undefined;
  if((step?.artifactType||meta?.artifactType||choice(w)?.facts.stage||"")!==stage)continue;
  const row=rows.get(w.activityId)??add(w.activityId,step);
  row.work.push(w);work.push(w);taskRows.set(w.taskId,row);
  const t=observations.get(w.taskId);
  if(!t||t.state!==w.state||t.attempts!==(w.attempts??0)||t.endMs<t.startMs)continue;
  timed++;start=Math.min(start,t.startMs);end=Math.max(end,t.endMs);
  row.ms=(row.ms??0)+t.endMs-t.startMs;
 }
 const usage:Usage[]=[],unbound:Usage[]=[];
 for(const u of d?.passport?.usage??[]){
  const id=u.taskKey&&ledger.get(u.taskKey);
  const row=id?taskRows.get(id):undefined;
  if(u.stage?u.stage!==stage:!row&&(!!stage||!!id&&d?.work.some(w=>w.taskId===id)))continue;
  usage.push(u);
  if(row)row.usage.push(u);else unbound.push(u);
 }
 const failed=work.filter(w=>w.failureCode||w.result?.verdict==="FAIL"||w.state==="UNKNOWN");
 return {rows:[...rows.values()],work,usage,unbound,failed,metrics:totals(usage),
  elapsed:timed&&timed===work.length?end-start:undefined,
  retries:work.reduce((sum,w)=>sum+Math.max(0,(w.attempts??0)-1),0)};
}
export function duration(ms?:number){
 if(ms==null)return "—";
 const s=Math.floor(ms/1000);
 return s>=3600?Math.floor(s/3600)+" ч "+Math.floor(s%3600/60)+" мин":s>=60?Math.floor(s/60)+" мин "+s%60+" с":(ms/1000).toLocaleString("ru-RU",{maximumFractionDigits:1})+" с";
}
