import test from "node:test";
import assert from "node:assert/strict";
import {routeOrthogonal,segmentHits,labelPosition} from "../src/bpmn/edge-router.mjs";
const shapes=[{id:"a",x:0,y:0,width:80,height:40},{id:"b",x:300,y:0,width:80,height:40},{id:"obstacle",x:140,y:-25,width:110,height:90},{id:"c",x:100,y:180,width:80,height:40}];
const edges=[{id:"forward",source:"a",target:"b"},{id:"return",source:"b",target:"a"},{id:"down",source:"b",target:"c"}];
test("routes go around blocks including return flows",()=>{
 const {routes,failed}=routeOrthogonal(shapes,edges);
 assert.deepEqual(failed,[]);
 for(const e of edges){const points=routes[e.id];assert.ok(points.length>=2);
 for(let i=1;i<points.length;i++){assert.ok(points[i].x===points[i-1].x||points[i].y===points[i-1].y);for(const shape of shapes.filter(s=>s.id!==e.source&&s.id!==e.target))assert.equal(segmentHits(points[i-1],points[i],shape),false);}}
 assert.notDeepEqual(routes.forward,[...routes.return].reverse());
});
test("reports unsupported endpoints and bounded workloads without fabricating routes",()=>{
 const r=routeOrthogonal(shapes,[{id:"unknown",source:"a",target:"missing"}]);assert.deepEqual(r.failed,["unknown"]);assert.deepEqual(r.routes,{});
 const crowded=Array.from({length:181},(_,i)=>({id:String(i),x:i*100,y:0,width:60,height:40}));
 assert.equal(routeOrthogonal(crowded,edges).failed.length,3);
});
test("edge labels avoid block rectangles",()=>{
 const p=labelPosition([{x:80,y:20},{x:80,y:100},{x:300,y:100},{x:300,y:20}],60,20,shapes,[]);
 assert.ok(p);for(const r of shapes)assert.ok(p.x+p.width<=r.x||r.x+r.width<=p.x||p.y+p.height<=r.y||r.y+r.height<=p.y);
});
