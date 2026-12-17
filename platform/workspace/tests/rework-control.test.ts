import test from "node:test";
import assert from "node:assert/strict";
import {saving,diffLines,hunks,formats,changes,exactEdit,type TransferAudit} from "../src/bpmn/rework-control.ts";
import type {Work} from "../src/bpmn/runtime-api";

test("diff preserves both sides, whitespace, CRLF, missing final newline and Unicode",()=>{
 for(const [a,b] of [["","new\n"],["old",""],["🚀\r\nx\n","🚀\nx"],["a\nb\nc\nd\n","a\nx\nc\nxx\nd\n"],["a\n".repeat(1400)+"y","b\n".repeat(1450)+"z"]]){
  const rows=diffLines(a,b);
  assert.equal(rows.filter(x=>x.kind!=="add").map(x=>x.text).join(""),a);
  assert.equal(rows.filter(x=>x.kind!=="delete").map(x=>x.text).join(""),b);
  assert.deepEqual(hunks(rows).flat().filter(x=>x.kind!=="same"),rows.filter(x=>x.kind!=="same"));
 }
});
test("only count a comparable byte measurement",()=>{
 assert.equal(saving({bytes:13,equivalent:100} as TransferAudit),87);
 assert.equal(saving({bytes:123,equivalent:100} as TransferAudit),-23);
 assert.equal(saving({bytes:1} as TransferAudit),null);
 assert.equal(formats({existing:true,textEdits:2}),"textEdits × 2");
});
test("compare rework and integration against their own input including new files",()=>{
 const doc=(files:Record<string,string>)=>JSON.stringify({title:"A",summary:"B",schemaVersion:"1.0",stepId:"code",nodes:[],apiChange:"NONE",files});
 for(const key of ["artifact","previousRevision"]){
  const w={inputs:{[key]:doc({a:"1",b:"2"})},result:{artifact:doc({a:"new",b:"2",c:"3"})}} as unknown as Work;
  assert.deepEqual(changes(w)?.map(c=>c.target),["FILE:a","FILE:c"]);
 }
});
test("extract exact text edit after earlier inserts",()=>{
 assert.deepEqual(exactEdit({offset:2,newOffset:4,removed:1,inserted:3},"🚀a!","🚀__abc!"),{before:"a",after:"abc"});
 assert.equal(exactEdit({offset:1},"abc","a"),null);
});
