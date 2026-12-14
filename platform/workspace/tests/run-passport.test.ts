import test from "node:test";
import assert from "node:assert/strict";
import {counters,collaboration} from "../src/bpmn/run-passport.ts";
import {oversizedStatements} from "../src/bpmn/artifact-document.ts";
test("cached tokens are included in input, missing data stays unknown",()=>{
 const row={stage:"requirements",operation:"collective.review",role:"qa",model:null,input:300,output:12,cached:200,calls:2};
 assert.deepEqual(counters([row,{...row,input:null,output:null,cached:null,calls:1}]),{calls:3,known:2,input:300,output:12,cached:200,total:312});
 assert.equal(counters([{...row,cached:null}]).cached,null);
});
test("describe each stage once using the deployed role policy",()=>{
 const step={id:"a",name:"a",operation:"collective.review",kind:"AGENT",role:"qa",assignee:"worker",artifactType:"code",collectivePolicy:"developer;architect,qa;2"};
 assert.deepEqual(collaboration([step,step]),[{stage:"code",owner:"developer",peers:["architect","qa"],rounds:"2"}]);
});
test("statement correction targets node 11 by ID, preserves Unicode and leaves original intact",()=>{
 const nodes=Array.from({length:12},(_,i)=>({id:"REQ_"+i,title:"Calculation",kind:"REQUIREMENT",links:[],statement:"🧮".repeat(1500)}));
 nodes[11].statement+="!";
 const rows=oversizedStatements({stepId:"requirements",title:"",summary:"",schemaVersion:"1.0",apiChange:"NONE",nodes,files:{}});
 assert.equal(rows.length,1);assert.equal(rows[0].index,11);assert.equal(rows[0].size,1501);
 assert.match(rows[0].text,/REQ_11/);assert.ok(nodes[11].statement.endsWith("!"));
});

import {reviewCycle} from "../src/bpmn/run-passport.ts";
test("review counter restarts after human rework and ignores other stages",()=>{
 const steps=[{id:"check",name:"",kind:"AGENT",role:"qa",operation:"collective.review",artifactType:"requirements",assignee:"",collectivePolicy:"analyst;architect,qa;2"}];
 const row=(operation:string,artifactType="requirements")=>({taskId:operation,activityId:"check",operation,kind:"AGENT",assignee:"",state:"COMPLETE",inputs:{},inputSha256:"",result:{_sdd:{artifactType}},actor:null});
 const work=[row("collective.integrate"),row("agent.rework"),row("collective.integrate"),row("collective.integrate","api"),{...row("collective.review"),state:"PENDING"}];
 assert.equal(reviewCycle(work,steps)?.count,1);
});
