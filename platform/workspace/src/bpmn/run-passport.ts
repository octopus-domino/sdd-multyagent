import type {Usage,RouteStep} from "./runtime-api.ts";
export function counters(rows:Usage[]){
 const calls=rows.reduce((n,r)=>n+r.calls,0);
 const measured=rows.filter(r=>r.input!==null&&r.output!==null);
 const known=measured.reduce((n,r)=>n+r.calls,0);
 const input=measured.reduce((n,r)=>n+r.input!,0),output=measured.reduce((n,r)=>n+r.output!,0);
 return {calls,known,input,output,total:input+output,cached:known&&measured.every(r=>r.cached!==null)?measured.reduce((n,r)=>n+r.cached!,0):null};
}
export function collaboration(steps:RouteStep[]){
 const stages=new Map<string,string>();
 for(const step of steps)if(step.collectivePolicy&&step.artifactType)stages.set(step.artifactType,step.collectivePolicy);
 return [...stages.entries()].map(([stage,policy])=>{
  const [owner,team,rounds]=policy.split(";");
  return {stage,owner,peers:(team??"").split(",").filter(Boolean),rounds};
 });
}
export const availability:Record<string,string>={
 FINISHED:"Запуск завершён. История доступна для просмотра.",
 INCOMPATIBLE:"Проверьте допуск стенда и наличие коллективного ревью в опубликованном процессе.",
 NO_PIN:"Ожидается закрепление пакета знаний.",
 BUSY:"Дождитесь задания человеку и завершения всех автоматических операций. Неопределённые результаты требуют сверки.",
 PIN_CHANGED:"Изменился закреплённый пакет знаний. Настройки прежнего пакета не применяются.",
 READY:"Общую память можно включить для этого запуска.",
 ENABLED:"Общая память включена."
};

export function reviewCycle(work:import("./runtime-api.ts").Work[],steps:RouteStep[]){
 const current=work.find(w=>["PENDING","CLAIMED"].includes(w.state)&&steps.some(s=>s.id===w.activityId&&s.artifactType));
 const stage=steps.find(s=>s.id===current?.activityId)?.artifactType;
 const policy=collaboration(steps).find(p=>p.stage===stage);
 if(!current||!policy)return;
 let count=0;
 for(const w of work){
  if(w.state!=="COMPLETE"||(w.result._sdd as {artifactType?:string}|undefined)?.artifactType!==stage)continue;
  if(["agent.execute","agent.rework"].includes(w.operation))count=0;
  if(w.operation==="collective.integrate")count++;
 }
 return {...policy,count,operation:current.operation};
}

// Roll up measured and unmeasured responses separately so a missing metric never becomes zero.
export function roleUsage(rows:Usage[]){
 const groups=new Map<string,Usage>();
 for(const row of rows){
  const key=JSON.stringify([row.stage,row.role,row.operation,row.model,row.input==null,row.output==null,row.cached==null]);
  const prior=groups.get(key);
  if(!prior){
   groups.set(key,{role:row.role,stage:row.stage,operation:row.operation,model:row.model,calls:row.calls,input:row.input,output:row.output,cached:row.cached});
   continue;
  }
  prior.calls+=row.calls;
  for(const field of ["input","output","cached"] as const)if(row[field]!=null)prior[field]=(prior[field]??0)+row[field];
 }
 return [...groups.values()];
}
