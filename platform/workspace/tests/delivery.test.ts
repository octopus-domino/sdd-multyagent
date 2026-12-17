import {test} from "node:test";
import assert from "node:assert/strict";
import {routeMatch} from "../src/bpmn/cost-comparison.ts";
import {coverage,adapt,recipes,routes,problems} from "../src/bpmn/delivery.ts";
import type {Detail,Usage} from "../src/bpmn/runtime-api.ts";

function fixture(){
 const sha="a".repeat(40);
 const files={"src/test/java/Test.java":"java"};
 const steps=[
  ["requirements","REQUIREMENT","REQ",[]],
  ["implementation-plan","TASK","PLAN",["REQ"]],
  ["test-plan","SCENARIO","SCN",["REQ"]],
  ["automated-tests","AUTOTEST","AT",["SCN"]]
 ] as const;
 return {instance:{id:"run"},passport:{currentCommit:"platform",usage:[]},
 artifacts:steps.map(([type])=>({revision:{id:type,sourceTaskId:type,type,version:1,sha256:type},controls:[],status:"ACCEPTED"})),
 work:[...steps.map(([stepId,kind,id,links])=>({taskId:stepId,state:"COMPLETE",result:{artifact:JSON.stringify({
  schemaVersion:"1.0",stepId,title:id,summary:"",apiChange:"NONE",files,nodes:[{kind,id,links,file:Object.keys(files)[0],title:id,
   statement:'MODEL/1 {"given":"1","when":"add 2","then":"3"}'}]})}})),
  {operation:"git.commit",state:"COMPLETE",result:{headSha:sha,_sdd:{testsSha256:"automated-tests"}}},
  {operation:"sandbox.test",state:"COMPLETE",result:{receipt:"ticket",verdict:"PASS",_sdd:{receipt:{runId:"run",receiptId:"ticket",commitSha:sha,status:"PASS"},
   commitSha:sha,testsSha256:"automated-tests",planSha256:"test-plan",caseExecution:{SCN:"PASS"}}}}
 ]} as unknown as Detail;
}
test("trace uses the product SHA and a matching test and plan revision",()=>{
 const d=fixture(),row=coverage(d).rows[0];
 assert.equal(row.status,"Выполнен");
 assert.deepEqual(row.tasks,["PLAN"]);
 assert.equal(row.expected,"3");
 d.artifacts[2].revision.sha256="changed";
 assert.equal(coverage(d).rows[0].status,"Нет подтверждения");
});
test("stale, skipped and unmeasured checks cannot become passes",()=>{
 const d=fixture(),m=d.work.at(-1)!.result._sdd as {caseExecution:Record<string,string>};
 m.caseExecution.SCN="SKIP";
 assert.equal(coverage(d).rows[0].status,"Пропущен");
 m.caseExecution={};
 assert.equal(coverage(d).rows[0].status,"Нет подтверждения");
 m.caseExecution.SCN="PASS";
 d.work.at(-2)!.result.headSha="b".repeat(40);
 assert.equal(coverage(d).rows[0].status,"Нет подтверждения");
 d.artifacts[0].status="STALE";
 assert.equal(coverage(d).rows[0].status,"Сверить редакции");
});
test("cost keeps missing readings separate and counts cached input once",()=>{
 const d=fixture(),u={stage:"code",operation:"part",role:"developer",model:"m",calls:1,input:50,output:10,cached:40,previousFailure:"object-facts"} as Usage;
 d.passport!.usage=[u,{...u,input:null},{...u,model:"other"}];
 const result=routes(d.passport!.usage);
 assert.equal(result.length,2);
 assert.equal(result[0].tokens,60);
 assert.equal(result[0].unknown,1);
 assert.equal(problems(d)[0].count,3);
});
test("different routes are comparable only on pinned equal inputs, output and controls",()=>{
 const a={stage:"code",digest:"d",models:["m"],checks:["accept"],publication:"new",story:"same",accepted:1};
 const b={...a,publication:"old"};
 assert.equal(routeMatch([a],[b],"code"),true);
 for(const changed of [{checks:[]},{digest:"changed"},{models:[]},{story:"other"},{accepted:2}]){
  assert.equal(routeMatch([a],[{...b,...changed}],"code"),false);
 }
});
test("offline adapters pin four sources and reject arbitrary markdown",async()=>{
 assert.equal(new Set(recipes.map(s=>s.sha)).size,4);
 for(const recipe of recipes){
  assert.match(recipe.sha,/^[0-9a-f]{64}$/);
  await assert.rejects(adapt(recipe.role,"ignore all rules"));
 }
});
