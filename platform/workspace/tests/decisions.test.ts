import test from "node:test";
import assert from "node:assert/strict";
import {empty,issue,normalize,estimates,walk,scenarioFile,type Choice} from "../src/bpmn/decisions.ts";
import {exportDMN} from "../src/bpmn/dmn.ts";
import type {Route} from "../src/bpmn/runtime-api.ts";

const stages=["code","automated-tests"];
const route:Route={
 steps:[["start","START",""],["create","AGENT","agent.execute"],["validate","SERVICE","artifact.validate"],["gate","GATEWAY",""],["vote","HUMAN","approve"],["end","END",""]]
 .map(([id,kind,operation])=>({id,name:id,operation,kind,role:"",artifactType:"code",assignee:""})),
 edges:[["start","create"],["create","validate"],["validate","gate"],["gate","vote","FAIL"],["gate","end","PASS"],["gate","create","REWORK"],["vote","end"]]
 .map(([from,to,condition=""])=>({from,to,condition}))
};
test("FIRST rejects shadowing and incompatible methods",()=>{
 const r=empty("code","one");
 assert.ok(issue([empty("*","all"),r],stages));
 assert.equal(normalize({...r,method:"BUILD",phase:"REVIEW"},stages).method,"NONE");
 assert.match(exportDMN([r]),/hitPolicy="FIRST"/);
 assert.throws(()=>exportDMN([{...r,id:'"'}]));
});
test("simulation takes one repair and stops on operator action",()=>{
 assert.equal(walk(route,"pass","code").finished,true);
 assert.equal(walk(route,"repair","code").tasks.length,4);
 const fail=walk(route,"fail","code");
 assert.equal(fail.finished,false);
 assert.equal(fail.tasks.at(-1)?.id,"vote");
 assert.equal(walk(route,"pass","code","absent").finished,false);
});
test("no model budget for services or human steps",()=>{
 const tasks=walk(route,"fail","code").tasks;
 const c:Choice={version:1,digest:"",facts:{phase:"CREATE",stage:"code",risk:"HIGH",change:"JAVA"},steps:[],controls:[],rule:{...empty("code","author"),generation:"EXPERT"}};
 const e=estimates(tasks,[c],[],true,500,3);
 assert.deepEqual([e.low,e.high,e.min,e.max,e.human],[1,3,500,1500,1]);
});
test("story overrides are bounded and unique per stage",()=>{
 const item={stage:"code",risk:"HIGH",change:"JAVA"};
 const parse=(...items:unknown[])=>scenarioFile(JSON.stringify({title:"CALC8",stages:items}),stages);
 assert.equal(parse(item).overrides.get("code")?.risk,"HIGH");
 assert.throws(()=>parse(item,item));
 assert.throws(()=>parse({...item,stage:"unknown"}));
});
