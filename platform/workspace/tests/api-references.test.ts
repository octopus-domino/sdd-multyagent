import test from "node:test";
import assert from "node:assert/strict";
import {missingRefs,referenceRemark} from "../src/bpmn/api-references.ts";
test("three missing response links produce one actionable finding",()=>{
 const ref="#/components/schemas/Error";
 const responses=Object.fromEntries(["400","413","422"].map(status=>[status,{schema:{$ref:ref}}]));
 const spec={paths:{"/calculate":{post:{responses}}},components:{schemas:{error:{}}}};
 const missing=missingRefs(JSON.stringify(spec));
 assert.equal(missing.length,1);
 assert.equal(missing[0].uses.length,3);
 assert.match(referenceRemark(missing),/POST \/calculate/);
 assert.ok(referenceRemark(missing).includes(ref));
 assert.ok(referenceRemark([{ref,uses:["X".repeat(2200)]}]).length<=2000);
 Object.assign(spec.components.schemas,{Error:{$ref:ref}});
 assert.deepEqual(missingRefs(JSON.stringify(spec)),[]);
});
test("local pointers handle escapes, arrays and cycles without resolving remote hosts or prototype keys",()=>{
 const refs=["#/a~1b/~0/0","#/a~1b/~0/01","#/constructor","#/a~1b/%7E0/0","https://example.org"];
 assert.deepEqual(missingRefs(JSON.stringify({"a/b":{"~":[{}]},list:refs.map($ref=>({$ref}))})).map(x=>x.ref).sort(),[refs[1],refs[2]]);
 assert.deepEqual(missingRefs("{"),[]);
});
