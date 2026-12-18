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
  ["automated-tests","AUTOTEST","AT",["SCN"]],
  ["code","IMPLEMENTATION","SOURCE",["REQ"]]
 ] as const;
 return {instance:{id:"run"},passport:{currentCommit:"platform",usage:[]},
 artifacts:steps.map(([type])=>({revision:{id:type,sourceTaskId:type,type,version:1,sha256:type},controls:[],status:"ACCEPTED"})),
 work:[...steps.map(([stepId,kind,id,links])=>({taskId:stepId,state:"COMPLETE",result:{artifact:JSON.stringify({
  schemaVersion:"1.0",stepId,title:id,summary:"",apiChange:"NONE",files,nodes:[{kind,id,links,file:Object.keys(files)[0],title:id,
   statement:'MODEL/1 {"given":"1","when":"add 2","then":"3"}'}]})}})),
  {operation:"git.commit",state:"COMPLETE",result:{headSha:sha,_sdd:{codeSha256:"code",testsSha256:"automated-tests"}}},
  {operation:"sandbox.test",state:"COMPLETE",result:{receipt:"ticket",verdict:"PASS",_sdd:{receipt:{runId:"run",receiptId:"ticket",commitSha:sha,status:"PASS"},
   commitSha:sha,codeSha256:"code",testsSha256:"automated-tests",planSha256:"test-plan",caseExecution:{SCN:"PASS"}}}}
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

test("coverage counters require the measured code revision and distinguish zero from missing",()=>{
 const d=fixture();
 const receipt=(d.work.at(-1)!.result._sdd as {receipt:object}).receipt;
 Object.assign(receipt,{coverage:{LINE_COVERED:0,LINE_MISSED:3,METHOD_COVERED:-1,METHOD_MISSED:2}});
 assert.deepEqual(coverage(d).measures,[{label:"Строки",hit:0,total:3}]);
 d.artifacts.at(-1)!.revision.sha256="other";
 assert.deepEqual(coverage(d).measures,[]);
});

test("case evidence cannot follow a changed implementation or a stale receipt",()=>{
 const d=fixture();
 d.artifacts.at(-1)!.revision.sha256="other";
 assert.equal(coverage(d).rows[0].status,"Нет подтверждения");
 d.artifacts.at(-1)!.revision.sha256="code";
 Object.assign(d.work.at(-1)!.result._sdd as object,{codeSha256:"old"});
 assert.equal(coverage(d).sha,undefined);
});

import {benchmark} from "../src/bpmn/run-benchmark.ts";
test("benchmark counts cached input once, pages and retries, withholds incomplete results",()=>{
 const d=fixture(),stages=d.artifacts.map(a=>a.revision.type);
 const entry={calls:1,stage:"code",operation:"artifact.part",input:800,cached:500,output:200,taskKey:"t",previousFailure:"reason"} as Usage;
 d.passport!.usage=[entry,{...entry,operation:"format.repair"}];
 const result=benchmark(d,stages);
 assert.equal(result.total.tokens,2000);
 assert.equal(result.total.recurring,1);
 assert.equal(result.total.pages,1);
 assert.equal(result.rows.find(row=>row.stage==="code")?.perObject,2000);
 assert.equal(result.resume,"UNKNOWN");
 assert.equal(result.clean,"OVER");
 d.instance.state="ENDED";
 assert.equal(benchmark(d,stages).resume,"UNKNOWN");
 d.clock={automaticMs:7200001,humanOnlyMs:1000,elapsedMs:7201001,decisions:1};
 assert.equal(benchmark(d,stages).resume,"OVER");
 d.clock={automaticMs:7200000,humanOnlyMs:1000,elapsedMs:7201000,decisions:1};
 assert.equal(benchmark(d,stages).resume,"WITHIN");
 d.passport!.usage.push({...entry,input:null});
 assert.equal(benchmark(d,stages).resume,"UNKNOWN");
 assert.equal(benchmark(d,stages).rows.find(row=>row.stage==="code")?.perObject,null);
 d.passport!.usage=[{...entry,input:3000001}];
 assert.equal(benchmark(d,stages).resume,"OVER");
});
test("unapproved plan or tests cannot confirm a matching receipt",()=>{
 for(const index of [2,3]){
  const d=fixture();
  d.artifacts[index].status="DRAFT";
  assert.equal(coverage(d).sha,undefined);
  assert.notEqual(coverage(d).rows[0].status,"Выполнен");
 }
});
