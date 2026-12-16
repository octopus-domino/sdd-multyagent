import {test} from "node:test";
import assert from "node:assert/strict";
import {indexGraph,impact,delta,type Frame,type Vertex} from "../src/bpmn/product-network.ts";
function row(key:string,target:string):Vertex{return {key,id:key,title:key,links:[{type:"depends",target}],file:"",body:"x",kind:"NOTE",source:"markdown",version:1,share:false,sha:key};}
const frame:Frame={project:"p",head:"x",version:1,history:[],nodes:[row("A","B"),row("B","A"),row("C","B"),row("D","E")],pending:[],stale:{}};
test("local impact follows reverse edges and terminates on cycles",()=>{
 assert.deepEqual([...impact(indexGraph(frame).reverse,["A"])],["A","B","C"]);
});
test("historical comparison separates retired knowledge and invalidation",()=>{
 const newer={...frame,nodes:[row("A","B"),{...row("B","A"),sha:"new"},row("D","E"),row("F","A")],stale:{A:["dependency"]}};
 assert.deepEqual(delta(frame,newer).map(v=>v.state),["Статус изменён","Изменено","Удалено","Добавлено"]);
});
