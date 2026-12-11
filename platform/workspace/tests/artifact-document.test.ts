import {test} from "node:test";
import assert from "node:assert/strict";
import {parseArtifact,requirementGroups,changeNode,addRequirement,artifactIssue,documentDiff,remarkFeedback,validFeedback,addTypedNode,editNodeFields,parseHumanEditRef} from "../src/bpmn/artifact-document.ts";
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

test("typed review editing preserves IDs, existing properties and unrelated nodes",()=>{
 const doc=parseArtifact(raw)!;
 const next=editNodeFields(doc,"REQ_ONE",{statement:"Exact human text"});
 assert.equal(next.nodes[0].statement,"Exact human text");assert.equal(next.nodes[0].id,doc.nodes[0].id);
 assert.deepEqual(next.nodes[1],doc.nodes[1]);assert.equal(next.nodes[0].extra,"preserve");
 const added=addTypedNode(doc);assert.equal(added.nodes.length,4);assert.deepEqual(added.nodes.slice(0,2),doc.nodes);
 const other={...doc,stepId:"architecture",nodes:[]};
 const adr=addTypedNode(other).nodes[0];assert.equal(adr.kind,"ADR");assert.match(adr.id,/^ARCHITECTURE_/);
});
test("human edit is distinct from ordinary feedback",()=>{
 const ref=JSON.stringify({schemaVersion:"sdd-human-edit-1",baseSha256:"a".repeat(64),artifactSha256:"b".repeat(64),role:"architect",actor:"architect-reviewer",note:"Exact edit"});
 assert.equal(parseHumanEditRef(ref)?.actor,"architect-reviewer");
 assert.equal(parseHumanEditRef(remarkFeedback([{target:"REQ_ONE",text:"Clarify"}])),null);
 assert.equal(parseHumanEditRef(ref.replace("a".repeat(64),"bad")),null);
});
