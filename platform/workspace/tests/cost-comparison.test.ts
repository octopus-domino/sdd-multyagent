import {test} from "node:test";
import assert from "node:assert/strict";
import {compareStages} from "../src/bpmn/cost-comparison.ts";

test("match by stage and omit incomplete deltas",()=>{
 const a={stage:"api",calls:3,tokens:300,unknown:0};
 assert.equal(compareStages([a],[{...a,tokens:800}])[0].delta,-500);
 for(const other of [{...a,unknown:1},{...a,calls:0},{...a,stage:"code"}]){
   assert.equal(compareStages([a],[other])[0].delta,null);
 }
 assert.throws(()=>compareStages([a],[a,a]));
 assert.throws(()=>compareStages([a],[{...a,tokens:-1}]));
});

import {qualityMatch,readCostFile} from "../src/bpmn/cost-comparison.ts";
test("v4 export round trip and comparison never assumes quality for missing evidence",()=>{
 const stages=[{stage:"api",calls:3,tokens:300,unknown:0}];
 assert.deepEqual(readCostFile({schemaVersion:4,stages}),stages);
 assert.throws(()=>readCostFile({schemaVersion:5,stages}));
 const q={stage:"api",checks:["artifact.accept"],models:["model"],publication:"route",story:"same",digest:"one",accepted:1};
 assert.equal(qualityMatch([q],undefined,"api"),"Нет снимка контроля");
 assert.equal(qualityMatch([q],[q],"api"),"Тот же результат и виды проверок");
 assert.equal(qualityMatch([q],[{...q,digest:"two"}],"api"),"Нужно сравнить содержание");
 assert.equal(qualityMatch([q],[{...q,checks:[]}],"api"),"Проверки не совпадают");
});
