import {test} from "node:test";
import assert from "node:assert/strict";
import {objectCosts} from "../src/bpmn/story-context.ts";
import type {ArtifactRevisionView,Usage,Work} from "../src/bpmn/runtime-api.ts";

test("cross-version retries, rejected calls, partial receipts and published artifacts",()=>{
 const base:Usage={stage:"api",operation:"agent.execute",role:"architect",model:null,input:80,output:20,cached:40,calls:1};
 const rev={revision:{id:"a",type:"api"},controls:[{kind:"artifact.accept"}],status:"PUBLISHED"} as ArtifactRevisionView;
 const rows=[base,{...base,epoch:"a",strategy:"OBJECT",input:null,output:null,unconfirmed:1},
  {...base,epoch:"b",strategy:"OBJECT",operation:"artifact.part",mcpCalls:3,requestBytes:400},
  {...base,operation:"consultation"},{...base,stage:"code"}];
 const work={state:"COMPLETE",taskId:"a",result:{_sdd:{artifactType:"api",retainedObjects:{ABC:"sha"}}}} as unknown as Work;
 const result=objectCosts(rows,[rev,rev],[work]);
 assert.equal(result.versions.length,3);
 assert.equal(result.versions[0].epoch,null);
 assert.equal(result.versions[1].unconfirmed,1);
 assert.equal(result.versions[2].mcpCalls,3);
 assert.equal(result.stages[0].perAccepted,200);
 assert.equal(result.stages[0].retained,1);
 assert.equal(result.stages[0].missing,1);
 assert.equal(result.stages[1].perAccepted,null);
 assert.equal(result.consultations.tokens,100);
});

import {inferenceReport} from "../src/bpmn/story-context.ts";
test("compare like operations with known versions only, preserve missing calls without pricing them as zero",()=>{
 const r:Usage={stage:"test-plan",operation:"agent.execute",role:"qa",model:"alpha",epoch:"v1",strategy:"OBJECT",input:80,output:20,cached:40,calls:1};
 const t={...r,trace:{calls:2,bytes:31,reads:4,repeats:1,batches:1,writes:1,omittedBytes:10,earlierPages:1},input:30};
 const a=inferenceReport([r,t,{...r,input:null,output:null,unconfirmed:1},{...r,operation:"consultation"},
  {...t,role:"dev"},{...t,model:"beta"},{...t,stage:"api"},{...t,operation:"review"},{...r,epoch:null}]);
 assert.equal(a.comparisons.length,1);
 assert.equal(a.comparisons[0].change,-50);
 assert.equal(a.measured,7);
 assert.equal(a.calls,8);
 assert.equal(a.tokens,450);
 assert.equal(a.covered,5);
 assert.equal(a.omittedBytes,50);
});

import {roleUsage,counters} from "../src/bpmn/run-passport.ts";
test("per-call rows and role summary reconcile without losing missing or cached usage",()=>{
 const r:Usage={stage:"test-plan",operation:"agent.execute",role:"qa",model:"alpha",input:80,output:20,cached:40,calls:1};
 const rows=[r,r,{...r,input:null,output:null,cached:null}];
 const groups=roleUsage(rows);
 assert.equal(groups.length,2);
 assert.deepEqual(counters(groups),counters(rows));
 assert.equal(counters(groups).total,200);
 assert.equal(r.calls,1);
});

import {epochLabel} from "../src/bpmn/story-context.ts";
test("separate routing epochs and transport profiles, exclude legacy unknowns and replays",()=>{
 const a:Usage={stage:"code",operation:"collective.review",role:"qa",model:"profile-a",epoch:"initial",strategy:"OBJECT",input:10,output:5,cached:0,calls:1};
 const b={...a,epoch:"initial|objects-v2",input:5};
 assert.match(epochLabel(b.epoch),/Старт.*v2/);
 const rows=[a,b,{...b,model:null},{...b,model:"profile-b"}];
 assert.equal(inferenceReport(rows).comparisons.length,1);
 const meta={artifactType:"code",objectReviews:{A:{mode:"REVIEW"},B:{mode:"RETAINED"}},retainedObjects:{B:"sha"},reviewRoute:"AUTHOR"};
 const w={state:"COMPLETE",taskId:"a",result:{_sdd:meta}} as unknown as Work;
 const replay={...w,taskId:"b",result:{_sdd:{...meta,reusedOpinionTaskId:"a"}}} as unknown as Work;
 const stage=objectCosts(rows,[],[w,w,replay]).stages[0];
 assert.deepEqual([stage.freshObjects,stage.retained,stage.authorReviews],[1,1,1]);
});
