import {test} from "node:test";
import assert from "node:assert/strict";
import {trace,documentText,combinations,encode,spec} from "../src/bpmn/model.ts";
import type {Frame,Vertex} from "../src/bpmn/product-network.ts";
const table={fields:["x"],domains:[["a","b"]],rows:[["a","yes"],["b","no"]],examples:[["a","yes"]]};
const v:Vertex={kind:"TABLE",key:"note:R",id:"R",title:"A | <tag>",source:"Model",sha:"hash",body:encode(table),links:[],share:false,file:"",version:1};
const f:Frame={project:"p",head:"abc",version:1,history:[],pending:[{author:"secret",id:"draft",base:"",patch:{project:"",base:"",ref:"",notes:[],paths:[]}}],stale:{},nodes:[v,{...v,kind:"TEST",id:"T",body:"check",key:"note:T",links:[{type:"verifies",target:v.key}]}]};
test("export only approved frame and escape user markdown",()=>{
 const text=documentText(f,false);
 assert.match(text,/yes/);assert.doesNotMatch(text,/secret|<tag>/);
 assert.equal(trace(f)[0].tests.length,1);
 assert.equal(trace({...f,stale:{"note:T":["git"]}})[0].tests.length,0);
});
test("bounded table editor and round trip",()=>{
 assert.deepEqual(combinations([["0","1"],["x"]]),[["0","x"],["1","x"]]);
 assert.throws(()=>combinations([["a","a"]]));
 assert.throws(()=>combinations(Array(11).fill(["0","1"])));
 assert.deepEqual(spec(v),{...table,initial:undefined});
 assert.equal(spec({...v,body:"not json"}),undefined);
});
import {checkSpec} from "../src/bpmn/model.ts";
test("review example errors and unreachable states before submitting",()=>{
 assert.equal(checkSpec(table),"");
 assert.match(checkSpec({...table,examples:[["a","no"]]}),/расходится/);
 const m={fields:["state","event"],initial:"a",domains:[["a","b"],["go"]],rows:[["a","go","a"],["b","go","a"]],examples:[["b","go","a"]]};
 assert.match(checkSpec(m),/Недостижимые/);
 m.rows[0][2]="b";
 assert.equal(checkSpec(m),"");
});
