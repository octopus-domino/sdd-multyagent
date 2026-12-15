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
