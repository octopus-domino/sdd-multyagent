import {test} from "node:test";
import assert from "node:assert/strict";
import {parseArtifact,requirementGroups,changeNode,addRequirement,artifactIssue,documentDiff,remarkFeedback,validFeedback} from "../src/bpmn/artifact-document.ts";
const raw=JSON.stringify({schemaVersion:"1.0",stepId:"requirements",title:"Calculator",summary:"Scope",nodes:[{id:"REQ_ONE",kind:"REQUIREMENT",title:"Add",statement:"Sum",links:[],extra:"preserve"},{id:"AC_ONE",kind:"CRITERION",title:"Example",statement:"1+2=3",links:["REQ_ONE"]}],files:{},apiChange:"NONE"});
test("requirements grouped with criteria, all original fields retained when edited",()=>{const doc=parseArtifact(raw)!;assert.equal(requirementGroups(doc).groups[0].criteria[0].id,"AC_ONE");const changed=changeNode(doc,"REQ_ONE",{statement:"Sum decimals"});assert.equal(changed.nodes[0].extra,"preserve");assert.equal(changed.nodes[0].id,"REQ_ONE");assert.deepEqual(changed.nodes[1],doc.nodes[1]);assert.equal(artifactIssue(changed),"");});
test("addition retains existing IDs and blocks empty fields",()=>{const next=addRequirement(parseArtifact(raw)!);assert.equal(next.nodes.length,4);assert.equal(next.nodes[3].links[0],next.nodes[2].id);assert.notEqual(artifactIssue(next),"");assert.equal(parseArtifact("{broken"),null);});

test("diff reports changed point only, keeps other nodes unchanged",()=>{
 const a=parseArtifact(raw)!;const b=changeNode(a,"REQ_ONE",{statement:"Sum decimals"});
 assert.deepEqual(documentDiff(a,b).map(c=>c.target),["REQ_ONE"]);
 const reordered=JSON.parse(JSON.stringify(a));
 reordered.nodes[0]={statement:reordered.nodes[0].statement,id:reordered.nodes[0].id,...reordered.nodes[0]};
 assert.equal(documentDiff(a,reordered).length,0);
});
test("feedback requires valid targets, no duplicates or empty comments",()=>{
 const doc=parseArtifact(raw)!;
 assert.equal(validFeedback(remarkFeedback([{target:"REQ_ONE",text:"Clarify"}]),doc),true);
 assert.equal(validFeedback(remarkFeedback([{target:"MISSING",text:"Clarify"}]),doc),false);
 assert.equal(validFeedback(remarkFeedback([{target:"REQ_ONE",text:" "}]),doc),false);
 assert.equal(validFeedback(remarkFeedback([{target:"REQ_ONE",text:"First"},{target:"REQ_ONE",text:"Second"}]),doc),false);
});
