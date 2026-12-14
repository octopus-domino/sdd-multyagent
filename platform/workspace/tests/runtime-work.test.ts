import {test} from "node:test";
import assert from "node:assert/strict";
import {activeConsultation,splitWork,discussionRoles} from "../src/bpmn/runtime-work.ts";
import type {Work,Route} from "../src/bpmn/runtime-api.ts";
const base:Work={taskId:"a",activityId:"review",operation:"human.review",kind:"HUMAN",assignee:"analyst-reviewer",state:"PENDING",inputs:{artifact:"{}"},inputSha256:"sha",result:{},actor:null};
const route:Route={steps:[{id:"review",name:"Review",kind:"HUMAN",role:"analyst",operation:"human.review",artifactType:"requirements",assignee:"analyst-reviewer"},{id:"agent",name:"Agent",kind:"AGENT",role:"architect",operation:"agent.review",artifactType:"requirements",assignee:"worker"}],edges:[]};
test("duplicate snapshots yield only one consultation and historical work never opens it",()=>{
 const history={...base,taskId:"old",state:"COMPLETE"};
 for(let i=0;i<20;i++){
  const rows=[history,...Array.from({length:i+1},()=>({...base}))];
  assert.equal(splitWork(rows).current.length,1);
  assert.equal(splitWork(rows).history.length,1);
  assert.equal(activeConsultation(rows,route,"analyst-reviewer")?.work.taskId,"a");
 }
 assert.equal(activeConsultation([history],route,"analyst-reviewer"),null);
 assert.equal(activeConsultation([base],route,"operator"),null);
 assert.equal(activeConsultation([base,{...base,taskId:"b"}],route,"analyst-reviewer"),null);
});

test("test-plan and code use the configured collective owner, not the requirements triad",()=>{
 assert.deepEqual(discussionRoles("qa;analyst,architect,developer,sdet;1"),["analyst","architect","developer","sdet","qa"]);
 assert.deepEqual(discussionRoles("developer;architect,lead,qa,sdet;2"),["architect","lead","qa","sdet","developer"]);
 assert.deepEqual(discussionRoles("qa;qa,architect;1"),[]);
 const step={...route.steps[0],artifactType:"test-plan",role:"qa",collectivePolicy:"qa;analyst,developer;1"};
 const v4:Route={steps:[step,{...route.steps[1],operation:"collective.review"}],edges:[]};
 const w={...base,assignee:"qa-reviewer"};
 assert.deepEqual(activeConsultation([w],v4,"qa-reviewer")?.teamRoles,["analyst","developer","qa"]);
});

import {storyText,workStatus} from "../src/bpmn/runtime-work.ts";
test("status distinguishes my decision, other reviewers, manual dispatch and an uncertain result",()=>{
 assert.equal(workStatus(base,base.assignee,true,false).tone,"mine");
 assert.equal(workStatus(base,"operator",true,true).tone,"waiting");
 const agent={...base,kind:"AGENT"};
 assert.equal(workStatus(agent,"operator",false,true).tone,"mine");
 assert.equal(workStatus(agent,"operator",false,false).tone,"waiting");
 assert.equal(workStatus(agent,"operator",true,true).text,"В очереди");
 assert.equal(workStatus({...agent,state:"CLAIMED"},"operator",false,true).text,"Выполняется");
 assert.equal(workStatus({...base,state:"UNKNOWN"},base.assignee,true,true).tone,"blocked");
});
test("use the completed Kaneo story for the heading, never a draft or arbitrary task output",()=>{
 const read={...base,operation:"kaneo.story.read",result:{story:"Калькулятор\n\nОписание"}};
 assert.equal(storyText([read,{...base,state:"COMPLETE",result:read.result}]),"");
 assert.equal(storyText([{...read,state:"COMPLETE"}]),read.result.story);
});

import {gitError} from "../src/git-errors.ts";
test("GitHub messages distinguish authentication, access, limits and transport",()=>{
 assert.match(gitError("bpmn-git-api-tree-403")!,/Contents/);
 assert.match(gitError("bpmn-git-api-create-422")!,/Создание ветки/);
 assert.match(gitError("bpmn-git-api-repo-401")!,/токен/);
 assert.match(gitError("bpmn-git-api-read-limit")!,/лимит/);
 assert.match(gitError("bpmn-git-api-read-tls")!,/сертификаты/);
 assert.equal(gitError("bpmn-git-api-other-body"),undefined);
});

import {stageProgress} from "../src/bpmn/runtime-work.ts";
import type {Detail} from "../src/bpmn/runtime-api.ts";
test("progress counts distinct stages, respects reopened work, stale revisions and blocked agents",()=>{
 const detail={instance:{state:"ACTIVE"},route,work:[],artifacts:[
  {revision:{type:"requirements",version:2},status:"PUBLISHED"},
  {revision:{type:"requirements",version:1},status:"SUPERSEDED"}
 ]} as unknown as Detail;
 assert.deepEqual(stageProgress(detail).map(r=>r.state),["Принято"]);
 detail.work=[base];
 assert.equal(stageProgress(detail)[0].state,"В работе");
 detail.work.push({...base,state:"UNKNOWN"});
 assert.equal(stageProgress(detail)[0].state,"Заблокировано");
 detail.work=[];
 detail.artifacts[0].status="STALE";
 assert.equal(stageProgress(detail)[0].state,"Нужна повторная проверка");
 assert.match(gitError("bpmn-git-api-tree-permission")!,/нехватку прав токена/);
});
