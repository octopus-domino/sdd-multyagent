import test from "node:test";
import assert from "node:assert/strict";
import {counters,collaboration} from "../src/bpmn/run-passport.ts";
import {reviewEditIssue,parseArtifact} from "../src/bpmn/artifact-document.ts";
test("cached tokens are included in input, missing data stays unknown",()=>{
 const row={stage:"requirements",operation:"collective.review",role:"qa",model:null,input:300,output:12,cached:200,calls:2};
 assert.deepEqual(counters([row,{...row,input:null,output:null,cached:null,calls:1}]),{calls:3,known:2,input:300,output:12,cached:200,total:312});
 assert.equal(counters([{...row,cached:null}]).cached,null);
});
test("describe each stage once using the deployed role policy",()=>{
 const step={id:"a",name:"a",operation:"collective.review",kind:"AGENT",role:"qa",assignee:"worker",artifactType:"code",collectivePolicy:"developer;architect,qa;2"};
 assert.deepEqual(collaboration([step,step]),[{stage:"code",owner:"developer",peers:["architect","qa"],rounds:"2"}]);
});
test("long test scenarios survive repeated review without shortening or masking invalid links",()=>{
 const nodes=[1500,1501,4270,2879,3868,3668].map((size,i)=>({id:"SC_"+i,title:"Calculation",kind:"SCENARIO",links:[],statement:"я".repeat(size)}));
 const raw=JSON.stringify({stepId:"test-plan",title:"Test",summary:"Cases",schemaVersion:"1.0",apiChange:"NONE",nodes,files:{}});
 const doc=parseArtifact(raw)!;
 assert.equal(reviewEditIssue(doc,raw),"");
 assert.equal(reviewEditIssue(parseArtifact(JSON.stringify(doc))!,raw),"");
 assert.deepEqual(doc.nodes,nodes);
 doc.nodes[0].links=["bad id"];
 assert.match(reviewEditIssue(doc,raw),/ссылки/);
});

import {reviewCycle} from "../src/bpmn/run-passport.ts";
test("review counter restarts after human rework and ignores other stages",()=>{
 const steps=[{id:"check",name:"",kind:"AGENT",role:"qa",operation:"collective.review",artifactType:"requirements",assignee:"",collectivePolicy:"analyst;architect,qa;2"}];
 const row=(operation:string,artifactType="requirements")=>({taskId:operation,activityId:"check",operation,kind:"AGENT",assignee:"",state:"COMPLETE",inputs:{},inputSha256:"",result:{_sdd:{artifactType}},actor:null});
 const work=[row("collective.integrate"),row("agent.rework"),row("collective.integrate"),row("collective.integrate","api"),{...row("collective.review"),state:"PENDING"}];
 assert.equal(reviewCycle(work,steps)?.count,1);
});

test("document capacity is separate from individual model replies and sandbox bytes",()=>{
 const file=JSON.stringify({openapi:"3.0.3",description:"x".repeat(12459)});
 const doc={schemaVersion:"1.0",stepId:"api",title:"API",summary:"API",apiChange:"NEW",
  nodes:[{id:"IF_1",title:"API",kind:"INTERFACE",operationId:"calculate",statement:"я".repeat(1800),links:[]}],
  files:{"openapi.json":file}};
 assert.equal(reviewEditIssue(doc,JSON.stringify(doc)),"");
 const code={...doc,stepId:"code",files:{"src/main/java/Example.java":"я".repeat(17000)}};
 assert.equal(reviewEditIssue(code,JSON.stringify(code)),"");
});
