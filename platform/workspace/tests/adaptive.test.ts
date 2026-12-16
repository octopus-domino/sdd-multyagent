import test from "node:test";
import assert from "node:assert/strict";
import {inferenceReport,configurationOpen,measuredTraffic,changePolicy} from "../src/bpmn/story-context.ts";
import type {Work,Usage} from "../src/bpmn/runtime-api.ts";

test("CALC7 keeps assembly and opens only at a stopped review",()=>{
 const w={kind:"AGENT",state:"UNKNOWN",attempts:2,failureCode:"bpmn-collective-reply-checks"} as Work;
 assert.equal(configurationOpen("ENABLED",[w]),true);
 assert.equal(configurationOpen("ENABLED",[{...w,state:"CLAIMED"}]),false);
 const p=changePolicy({contextMode:"COMPACT",strategy:"OBJECT",mcpReads:"16"},"adaptive","true");
 assert.equal(p.strategy,"OBJECT");
 assert.equal(changePolicy(p,"contextMode","FULL").adaptive,undefined);
});
test("cached tokens are a subset, unknown cache stays unknown",()=>{
 const row={input:100,output:7,cached:80,calls:1,mcpCalls:2,operation:"collective.review"} as Usage;
 assert.deepEqual(measuredTraffic([row,{...row,operation:"format.repair",cached:null,mcpCalls:0}]),
  {fresh:20,cached:80,output:14,split:1,generated:2,mcp:2,repairs:1,calls:2});
});
test("an identical role and stage cannot pair different work orders",()=>{
 const a={input:70,output:10,cached:40,calls:1,stage:"api",role:"qa",model:"m",epoch:"initial",strategy:"MCP",operation:"review",taskKey:"A"} as Usage;
 const b={...a,input:50,strategy:"DIRECT",taskKey:"B"};
 assert.equal(inferenceReport([a,b]).comparisons.length,0);
 assert.equal(inferenceReport([a,{...b,taskKey:"A"}]).comparisons[0].change,-25);
});
