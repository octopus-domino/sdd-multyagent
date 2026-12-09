import type {ApprovalRule,Route,RunApprovalView} from "./approval-types.ts";
export const approvalRoles:Record<string,string>={product:"Владелец продукта",analyst:"Аналитик",architect:"Архитектор",lead:"ИТ-лид",developer:"Разработчик",peer:"Независимый разработчик",qa:"QA",sdet:"Автотестировщик",devops:"DevOps",operations:"Сопровождение",security:"ИБ"};
export const artifactNames:Record<string,string>={STORY:"Пользовательская история",REQUIREMENTS:"Технические требования",ARCHITECTURE:"Архитектурное решение",ARCHITECTURE_MODEL:"Архитектурная модель",API:"API-контракт",TEST_PLAN:"Тестовые сценарии",CONTRACT_TESTS:"Контрактные тесты",IMPLEMENTATION_PLAN:"План реализации",CODE:"Исходный код / PR",AUTOTESTS:"Автотесты",QUALITY_REVIEW:"Ревью QA",DEVELOPER_REVIEW:"Техническое ревью",ARCHITECTURE_REVIEW:"Архитектурное ревью",PR_REVIEW:"Ревью ИТ-лида",DEPLOYMENT:"Скрипты и план поставки",RUNBOOK:"Руководство сопровождения",RELEASE_REVIEW:"Ревью комплекта поставки"};
export const approvalStatus:Record<string,string>={PENDING:"Ожидает решения",WAITING:"Ожидает предыдущих согласующих",APPROVE:"Согласовано",APPROVED:"Утверждено",REWORK:"На доработку",REJECT:"Отклонено",SUPERSEDED:"Утратило актуальность",CANCELLED:"Отменено"};
export const name=(key:string)=>approvalRoles[key]??key;
/** Предпросмотр параметров; решение о маршруте всегда принимает серверный DMN. */
export function previewRoute(type:string,rule:ApprovalRule,architecture:boolean,external:boolean,security:boolean):Route {
 const reviewers=[...rule.reviewers];
 if(architecture&&rule.architectureReviewer&&!reviewers.includes("architect"))reviewers.push("architect");
 if((external&&rule.externalReviewer||security&&rule.securityReviewer)&&!reviewers.includes("security")&&rule.owner!=="security")reviewers.push("security");
 return {type,owner:rule.owner,reviewers,mode:rule.mode,dueHours:rule.dueHours,reminderMinutes:rule.reminderMinutes,escalationHours:rule.escalationHours,escalationRole:rule.escalationRole,delegation:rule.delegation,externalEvidence:external&&["ARCHITECTURE","ARCHITECTURE_MODEL","API"].includes(type)};
}
/** Данные UI не являются допуском: сервер независимо проверяет Flowable, хеши и полномочия. */
export function approvalsReady(view:RunApprovalView|null,version:number):boolean {
 if(!view||!view.synchronized||view.runVersion!==version||!view.stored||view.stored.syncedRunVersion!==version)return false;
 const state=view.stored.state, ids=Object.values(state.activeKeys);
 return ids.length>0&&ids.every(id=>state.rounds.some(r=>r.id===id&&r.policyId===state.policyId&&r.status==="APPROVED"&&r.slots.length>0&&r.slots.every(s=>s.status==="APPROVE")));
}
