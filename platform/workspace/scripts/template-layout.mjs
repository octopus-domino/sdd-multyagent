/** Layout-only transformer for the committed SDD templates. Not for arbitrary imported BPMN. */
function relayoutTemplate(xml,templateId,router){
 const {routeOrthogonal,segmentHits,labelPosition}=router;
 const attr=s=>Object.fromEntries([...s.matchAll(/([\w:.-]+)="([^"]*)"/g)].map(m=>[m[1],m[2]]));
 const types=new Map([...xml.matchAll(/<bpmn:([\w]+)\s+([^>]*?)>/g)].map(m=>[attr(m[2]).id,m[1]]));
 const nodes=[...xml.matchAll(/<bpmndi:BPMNShape\b([^>]*?)>([\s\S]*?)<\/bpmndi:BPMNShape>/g)].map(m=>{
  const id=attr(m[1]).bpmnElement,b=attr(m[2].match(/<dc:Bounds\b([^>]*?)\/>/)?.[1]??"");
  const rect={id,x:+b.x,y:+b.y,width:+b.width,height:+b.height,round:/Event$|Gateway$/.test(types.get(id)??"")};
  const label=m[2].match(/<bpmndi:BPMNLabel\b[^>]*>[\s\S]*?<dc:Bounds\b([^>]*?)\/>[\s\S]*?<\/bpmndi:BPMNLabel>/);
  const a=label?attr(label[1]):null;
  return {id,type:types.get(id),rect,label:a?{id:id+"__label",x:+a.x,y:+a.y,width:+a.width,height:+a.height}:null,raw:m[0],attrs:m[1]};
 });
 const containerTypes=new Set(["lane","participant","group","process","subProcess"]);
 const blocked=nodes.filter(n=>!containerTypes.has(n.type)||n.type==="subProcess"&&!/isExpanded="true"/.test(n.attrs));
 const edges=[...xml.matchAll(/<bpmn:(sequenceFlow|association)\b([^>]*?)\/>/g)].map(m=>{let a=attr(m[2]);return {id:a.id,source:a.sourceRef,target:a.targetRef,name:a.name??"",type:m[1]};});
 const lanes=nodes.filter(n=>n.type==="lane").sort((a,b)=>a.rect.y-b.rect.y);
 const taskShapes=blocked.filter(n=>/Task$|callActivity|Event$|Gateway$/.test(n.type??""));
 const isLong=lanes.length>0&&lanes.every(n=>!n.attrs.includes('isHorizontal="false"'))&&Math.max(...lanes.map(n=>n.rect.width))>2000&&templateId!=="SDD_Support";
 if(isLong){
  const laneWidth=250,rowStep=156,top=64,left=36;
  const laneById=new Map();
  for(const m of xml.matchAll(/<bpmn:lane\b([^>]*?)>([\s\S]*?)<\/bpmn:lane>/g)){
   const lane=attr(m[1]).id;for(const x of m[2].matchAll(/<bpmn:flowNodeRef>([^<]+)<\/bpmn:flowNodeRef>/g))laneById.set(x[1],lane);
  }
  const assocSource=new Map(edges.filter(e=>e.type==="association").map(e=>[e.target,e.source]));
  const original=new Map(nodes.map(n=>[n.id,{...n.rect}]));
  const maxRow=Math.max(...taskShapes.map(n=>Math.round((n.rect.x+n.rect.width/2-243)/198)))+1;
  for(let i=0;i<lanes.length;i++){lanes[i].rect={...lanes[i].rect,x:left+i*laneWidth,y:top-40,width:laneWidth,height:top+maxRow*rowStep+84};}
  for(const n of blocked){
   const old=original.get(n.id),parent=assocSource.get(n.id),base=parent?original.get(parent):old;
   const laneId=laneById.get(parent??n.id);let li=lanes.findIndex(x=>x.id===laneId);if(li<0)li=Math.min(lanes.length-1,Math.max(0,Math.floor((base.y-36)/164)));
   const row=Math.round((base.x+base.width/2-243)/198);
   const cx=left+li*laneWidth+laneWidth/2,cy=top+row*rowStep+42;
   if(parent){n.rect={...n.rect,x:cx-72,y:cy+50};if(n.label)n.label={...n.label,x:cx-39,y:cy+50,width:Math.min(126,n.label.width)};}
   else {n.rect={...n.rect,x:cx-n.rect.width/2,y:cy-n.rect.height/2};if(n.label)n.label={...n.label,x:cx-n.label.width/2,y:cy+n.rect.height/2+6};}
  }
 }
 const nodeRects=blocked.map(n=>n.rect);
 const overlaps=(a,b)=>a.x<b.x+b.width&&a.x+a.width>b.x&&a.y<b.y+b.height&&a.y+a.height>b.y;
 const usedLabels=[];
 for(const n of blocked){if(!n.label)continue;const l=n.label,rr=n.rect;
  if(nodeRects.some(b=>overlaps(l,b))||usedLabels.some(b=>overlaps(l,b))){
   const choices=[{x:rr.x+rr.width+6,y:rr.y+(rr.height-l.height)/2},{x:rr.x+(rr.width-l.width)/2,y:rr.y+rr.height+6},{x:rr.x-l.width-6,y:rr.y+(rr.height-l.height)/2},{x:rr.x+(rr.width-l.width)/2,y:rr.y-l.height-6}];
   const found=choices.map(p=>({...l,...p})).find(a=>!nodeRects.some(b=>overlaps(a,b))&&!usedLabels.some(b=>overlaps(a,b)));if(found)n.label=found;
  }usedLabels.push(n.label);
 }
 const obs=blocked.flatMap(n=>[n.rect,...(n.label?[n.label]:[])]);
 const wanted=edges.filter(e=>nodeRects.some(n=>n.id===e.source)&&nodeRects.some(n=>n.id===e.target));
 let routed=routeOrthogonal(obs,wanted,10);
 if(routed.failed.length)routed=routeOrthogonal(obs,wanted,5);
 if(routed.failed.length)routed=routeOrthogonal(obs,wanted,1);
 if(routed.failed.length)throw Error(templateId+" unrouted: "+routed.failed.join(","));
 let crossings=0;
 for(const e of wanted){const pts=routed.routes[e.id];for(let i=1;i<pts.length;i++)for(const n of nodeRects)if(n.id!==e.source&&n.id!==e.target&&segmentHits(pts[i-1],pts[i],n))crossings++;}
 if(crossings)throw Error(templateId+" crossing "+crossings);
 const bounds=b=>`<dc:Bounds x="${b.x}" y="${b.y}" width="${b.width}" height="${b.height}"/>`;
 const originalSemantics=xml.split("<bpmndi:BPMNDiagram")[0];
 for(const n of nodes){let next=n.raw.replace(/<dc:Bounds\b[^>]*?\/>/,bounds(n.rect));if(n.type==="lane"&&isLong)next=next.replace(/isHorizontal="true"/,'isHorizontal="false"');
  if(n.label)next=next.replace(/(<bpmndi:BPMNLabel\b[^>]*>[\s\S]*?)<dc:Bounds\b[^>]*?\/>/,(_,a)=>a+bounds(n.label));xml=xml.replace(n.raw,next);}
 const allPaths=Object.values(routed.routes),labelObstacles=[...obs];
 xml=xml.replace(/<bpmndi:BPMNEdge\b([^>]*?)>([\s\S]*?)<\/bpmndi:BPMNEdge>/g,(raw,a,body)=>{
  const id=attr(a).bpmnElement,pts=routed.routes[id];if(!pts)return raw;
  const way=pts.map(p=>`<di:waypoint x="${p.x}" y="${p.y}"/>`).join("");
  const old=body.match(/<bpmndi:BPMNLabel\b[^>]*>[\s\S]*?<dc:Bounds\b([^>]*?)\/>[\s\S]*?<\/bpmndi:BPMNLabel>/);
  let label="";
  if(old){const bb=attr(old[1]),w=+bb.width,h=+bb.height;const loc=labelPosition(pts,w,h,labelObstacles,allPaths);if(loc){labelObstacles.push({id:id+"__label",...loc});label=`<bpmndi:BPMNLabel>${bounds(loc)}</bpmndi:BPMNLabel>`;}else label=old[0];}
  return `<bpmndi:BPMNEdge${a}>${way}${label}</bpmndi:BPMNEdge>`;
 });
 if(originalSemantics!==xml.split("<bpmndi:BPMNDiagram")[0])throw Error("Semantic XML changed");
 return {xml,report:{id:templateId,shapeCount:nodeRects.length,edges:wanted.length,vertical:isLong,crossings,unsupported:edges.length-wanted.length}};
}
export {relayoutTemplate};
