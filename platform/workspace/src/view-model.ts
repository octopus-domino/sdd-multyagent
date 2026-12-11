import type { Action, Decision, Draft, Identity, Stage, Status, Summary } from "./types.ts";

/** Словари интерфейса не меняют машинные статусы и роли. */
export const roleNames:Record<string,string>={architect:"Архитектор",analyst:"Аналитик",lead:"ИТ-лид",developer:"Разработчик",qa:"Тестировщик",sdet:"Автотестировщик",devops:"DevOps",operations:"Сопровождение"};
export const stageNames:Record<Stage,string>={DESIGN:"Проектирование",IMPLEMENT:"Реализация",RELEASE:"Подготовка поставки"};
export const statusNames:Record<Status,string>={READY:"В очереди",RUNNING:"В работе",WAITING_HUMAN:"На согласовании",BLOCKED:"Заблокировано",COMPLETE:"Процесс завершён"};
export const stepNames:Record<string,string>={requirements:"Технические требования",architecture:"Архитектурные решения (ADR)","architecture-model":"Архитектурная модель",api:"Контракт API", "test-plan":"Сценарии тестирования","contract-tests":"План контрактных тестов","implementation-plan":"План реализации",code:"Проект исходного кода","automated-tests":"Проект автотестов","quality-review":"Ревью качества","developer-review":"Техническое ревью","architecture-review":"Архитектурное ревью","pr-review":"Итоговое ревью ИТ-лида",deployment:"План поставки","runbook":"Руководство сопровождения","release-review":"Ревью готовности"};
export const can=(me:Identity,permission:string)=>me.permissions.includes(permission);
/** Последняя оценка QA только для текущего набора материалов. */
export function currentQA(summary:Summary):Decision|undefined {
  return summary.decisions.filter(d=>d.stage==="IMPLEMENT" && d.snapshotSha256===summary.snapshotSha256 && (d.decision==="QA_PASS"||d.decision==="QA_FAIL")).at(-1);
}
/** Предварительная доступность действий. Сервер повторно проверяет всё, включая квитанцию. */
export function allowedActions(me:Identity,summary:Summary,creator:string):Action[] {
  if(summary.status!=="WAITING_HUMAN"||me.id===creator||summary.graphVersion===1||((summary.graphVersion??0)>=3&&summary.approvalPhase!=="GATE")) return [];
  const actions:Action[]=[];
  if(summary.stage==="IMPLEMENT"&&can(me,"qa:IMPLEMENT")){
    if(!summary.decisions.some(d=>d.stage==="IMPLEMENT"&&d.snapshotSha256===summary.snapshotSha256&&d.decision==="QA_FAIL")) actions.push("QA_PASS");
    actions.push("QA_FAIL");
  }
  if(can(me,"gate:"+summary.stage)){
    const qa=currentQA(summary);
    if(summary.stage!=="IMPLEMENT"||(qa?.decision==="QA_PASS"&&qa.actor!==me.id)) actions.push("APPROVE");
    actions.push("REWORK");
  }
  return actions;
}
/** Предыдущая редакция того же артефакта, а не произвольный соседний результат. */
export function previousDraft(history:Draft[],selected:Draft):Draft|undefined {
  return history.filter(d=>d.stepId===selected.stepId&&d.attempt<selected.attempt).sort((a,b)=>b.attempt-a.attempt)[0];
}
export type DiffLine={kind:"same"|"add"|"remove";text:string};
/** Ограниченный LCS по строкам. Большие документы сравниваются рядом без выдуманной подсветки. */
export function lineDiff(before:string,after:string):DiffLine[]|null {
  const a=before.split(/\r?\n/), b=after.split(/\r?\n/);
  if(a.length>400||b.length>400) return null;
  const dp=Array.from({length:a.length+1},()=>new Uint16Array(b.length+1));
  for(let i=a.length-1;i>=0;i--) for(let j=b.length-1;j>=0;j--)
    dp[i][j]=a[i]===b[j]?dp[i+1][j+1]+1:Math.max(dp[i+1][j],dp[i][j+1]);
  const out:DiffLine[]=[];
  let i=0,j=0;
  while(i<a.length||j<b.length) {
    if(i<a.length&&j<b.length&&a[i]===b[j]){out.push({kind:"same",text:a[i]});i++;j++;}
    else if(i<a.length&&(j===b.length||dp[i+1][j]>=dp[i][j+1])) out.push({kind:"remove",text:a[i++]});
    else out.push({kind:"add",text:b[j++]});
  }
  return out;
}
/** Фактический исполнитель отображается только при READY/RUNNING. */
export function activeRole(me:Identity,row:{status:Status;step:number}):string {
  return ["READY","RUNNING"].includes(row.status)?roleNames[me.steps[row.step]?.role]??"—":"—";
}
