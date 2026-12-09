import test from "node:test";
import assert from "node:assert/strict";
import {parseConsultEvents} from "../src/consult-events.ts";
const events=()=>[
 {type:"RUN_STARTED",threadId:"thread",runId:"run"},
 {type:"TEXT_MESSAGE_START",messageId:"message",role:"assistant"},
 {type:"TEXT_MESSAGE_CONTENT",messageId:"message",delta:"Учебный ответ\nс переносом"},
 {type:"TEXT_MESSAGE_END",messageId:"message"},
 {type:"STATE_SNAPSHOT",snapshot:{contextPackageId:"package",sources:[],modelRevision:"v1",modelSha256:"a".repeat(64),contractSha256:"b".repeat(64)}},
 {type:"RUN_FINISHED",threadId:"thread",runId:"run"},
];
const sse=(values:unknown[])=>values.map(v=>"data: "+JSON.stringify(v)+"\n\n").join("");
test("AG-UI subset retains text and provenance",()=>{
 const value=parseConsultEvents(sse(events()),"thread","run");
 assert.equal(value.text,"Учебный ответ\nс переносом");
 assert.equal(value.meta.contextPackageId,"package");
});
test("reject truncated run",()=>assert.throws(()=>parseConsultEvents(sse(events().slice(0,-1)),"thread","run")));
test("reject mismatched run",()=>assert.throws(()=>parseConsultEvents(sse(events()),"thread","other")));
test("reject unexpected tool event",()=>{
 const data=events();data[2]={...data[2],type:"TOOL_CALL_START"};
 assert.throws(()=>parseConsultEvents(sse(data),"thread","run"));
});
test("reject wrong message id",()=>{
 const data=events();data[2]={...data[2],messageId:"other"};
 assert.throws(()=>parseConsultEvents(sse(data),"thread","run"));
});
