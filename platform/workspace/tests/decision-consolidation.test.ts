import test from "node:test";
import assert from "node:assert/strict";
import {consolidate,difference} from "../src/bpmn/decision-consolidation.ts";
import {decisionModel,decisionFeedback} from "../src/bpmn/decision-model.ts";

const remarks=[
 "Владельцу продукта закрепить сервер, REST API и проект UI за первым этапом, утвердить допуск форматов реализации UI для следующего этапа и предусмотреть приёмку полного продукта после реализации UI и подтверждения AC_UI в браузере.",
 "Владельцу продукта закрепить сервер, REST API и проект UI за первым этапом, оформить допуск форматов реализации UI для следующего этапа и предъявить полный продукт к приёмке после подтверждения AC_UI в браузере.",
 "Владельцу продукта зафиксировать сервер, REST API и проект UI как первый этап и допустить форматы для следующего этапа с реализацией UI. Полный продукт предъявить к приёмке после проверки AC_UI в браузере.",
 "Владельцу продукта закрепить сервер, REST API и проект UI за первым этапом, а допуск форматов реализации UI оформить для следующего этапа. Полный продукт предъявить к приёмке после проверки AC_UI в браузере.",
 "Человеку зафиксировать первый этап с сервером, REST API и проектом UI, сохранив реализацию UI после допуска форматов и приёмку полного продукта после проверки AC_UI в браузере.",
 "Человеку зафиксировать первый этап с сервером, REST API и проектом UI. Реализацию UI запланировать после допуска форматов, а приёмку полного продукта проводить после проверки AC_UI в браузере."
];
const items=remarks.map((recommendation,i)=>({id:"q-"+i,sourceTaskId:"t-"+i,from:i%2?"qa":"architect",to:"analyst",target:"DOCUMENT",severity:"QUESTION",observation:"Срок поставки",recommendation}));
const owner=[
 "Владельцу продукта предлагается закрепить сервер, REST API и проект UI за первым этапом и оформить допуск форматов реализации UI для следующего этапа.",
 "Владельцу продукта предлагается закрепить предъявление полного продукта к приёмке после реализации UI в допущенных форматах и проверки AC_UI в браузере."
].map((rationale,i)=>({id:items[i].id,status:"OPEN",rationale}));

test("CALC delivery and acceptance form one decision with eight sources",()=>{
 const proposals=consolidate(items,items,owner,"analyst");
 assert.equal(proposals.length,1,JSON.stringify(proposals.map(p=>p.text)));
 assert.equal(proposals[0].sources.length,8);
 assert.equal(proposals[0].points.length,3);
 const feedback=decisionFeedback([{key:"x",target:"DOCUMENT",items}],{x:proposals[0].text});
 for(const item of items)assert.ok(feedback.includes(item.id));
 assert.match(feedback,/AC_UI/);
});
test("different acceptance criteria, dates, polarity and approvals remain separate",()=>{
 for(const variant of ["Реализовать UI сразу.",remarks[0].replace("AC_UI","AC_API"),remarks[0].replace("после","до"),remarks[0]+" Только до 12 марта.",remarks[0].replace("утвердить","не утверждать")]){
  assert.equal(consolidate([items[0],{...items[1],recommendation:variant}],[],[],"analyst").length,2);
 }
});
test("distinct source tasks cannot borrow a disposition and exact copies retain provenance",()=>{
 const rows=consolidate([{...items[0],sourceTaskId:"new"}, {...items[1],recommendation:remarks[0]}],items,[owner[0]],"analyst");
 assert.equal(rows.length,1);
 assert.equal(rows[0].sources.length,2);
});
test("approval wording across stages and preserved alternatives",()=>{
 for(const target of ["API","TESTS","DEPLOY","RUNBOOK"]){
  const proposals=consolidate(["Закрепить лимит 10 секунд.","Зафиксировать лимит 10 секунд","Зафиксировать лимит 20 секунд"].map((recommendation,i)=>({...items[i],recommendation,target})),[],[],"analyst");
  assert.equal(proposals.length,2);
  assert.equal(proposals[0].sources.length,2);
 }
});
test("highlight numerical differences without hiding conditions",()=>{
 assert.deepEqual(difference(["После 10 минут ожидания","После 20 минут ожидания"],1),{start:"После",change:"20",end:"минут ожидания"});
});

test("legacy delivery questions with different wording stay together, unrelated questions remain independent",()=>{
 const decisions=items.map((item,i)=>({...item,observation:"Срок поставки "+i}));
 decisions.push({...items[0],id:"risk",observation:"Лимит",recommendation:"Установить 100"});
 const plan={taskId:"1",activityId:"p",kind:"SERVICE",operation:"collective.plan",state:"COMPLETE",assignee:"",actor:null,inputSha256:"hash",inputs:{artifact:"raw"},result:{reviewAction:"HUMAN",_sdd:{artifactType:"requirements",collectivePolicy:"policy",decisions}}};
 const {groups}=decisionModel([plan],"raw","requirements","policy");
 assert.deepEqual(groups.map(g=>g.items.length),[6,1]);
 assert.equal(decisionFeedback(groups,{[groups[0].key]:"Согласовано"}),"");
});

test("revision 11 retains provenance and conditional request in one delivery proposal",()=>{
 const decisions=[
  "Человеку подтвердить первый этап с сервером, REST API и проектом UI, а работающий UI реализовать после допуска форматов. Сослаться на запись решения в REQ_UI. Для приёмки полного продукта сохранить проверку AC_UI в браузере.",
  "Подтвердить сервер, REST API и проект UI на первом этапе и работающий UI после допуска форматов. Сохранить AC_UI в браузере для приёмки полного продукта.",
  "Привязать этапность к точной записи решения человека. Если записи нет, вынести на решение сервер, REST API и проект UI на первом этапе и работающий UI после допуска форматов. Сохранить браузерную проверку для приёмки полного продукта."
 ].map((recommendation,i)=>({...items[i],recommendation}));
 const proposals=consolidate(decisions,[],[],"analyst");
 assert.equal(proposals.length,1);
 assert.equal(proposals[0].sources.length,3);
 assert.match(proposals[0].text,/REQ_UI/);
 assert.match(proposals[0].text,/Если записи нет/);
 assert.match(proposals[0].text,/AC_UI/);
 assert.equal(consolidate([...decisions,{...decisions[0],recommendation:decisions[0].recommendation.replace("после допуска","до допуска")}],[],[],"analyst").length,2);
});
