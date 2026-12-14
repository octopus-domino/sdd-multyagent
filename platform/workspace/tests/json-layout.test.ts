import {test} from "node:test";
import assert from "node:assert/strict";
import {jsonLayout} from "../src/bpmn/json-layout.ts";

test("format nested files without changing number precision, escapes or duplicate keys",()=>{
 const text=String.raw`{"a":[true,null,{},[],{"x":"x , : \"[]\n"}],"a":9007199254740993123,"b":-1.0e+02}`;
 const pretty=jsonLayout(text);
 assert.ok(pretty.includes('\n  "a": [\n    true,'));
 assert.equal(jsonLayout(pretty,false),text);
 assert.equal(jsonLayout(pretty),pretty);
});
test("invalid draft remains available for repair",()=>{
 assert.equal(jsonLayout('{ "a": '),'{ "a": ');
 assert.equal(jsonLayout('{ "a": ',false),'{ "a": ');
});
