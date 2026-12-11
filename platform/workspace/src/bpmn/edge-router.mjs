/** Obstacle-aware rectilinear routing, independent of BPMN semantics and the DOM. */
function segmentHits(a,b,r){
  if(a.x===b.x)return a.x>r.x&&a.x<r.x+r.width&&Math.max(a.y,b.y)>r.y&&Math.min(a.y,b.y)<r.y+r.height;
  if(a.y===b.y)return a.y>r.y&&a.y<r.y+r.height&&Math.max(a.x,b.x)>r.x&&Math.min(a.x,b.x)<r.x+r.width;
  return true;
}

function simplify(points){
  const out=[];
  for(const p of points){
    const b=out.at(-1),a=out.at(-2);
    if(b&&p.x===b.x&&p.y===b.y)continue;
    if(a&&b&&((a.x===b.x&&b.x===p.x&&(b.y-a.y)*(p.y-b.y)>=0)||(a.y===b.y&&b.y===p.y&&(b.x-a.x)*(p.x-b.x)>=0)))out.pop();
    out.push({x:p.x,y:p.y});
  }
  return out;
}

function routeOrthogonal(shapes,edges,clearance=12){
  const failed=[],routes={};
  if(shapes.length>180||edges.length>180)return {routes,failed:edges.map(e=>e.id)};
  const byId=new Map(shapes.map(s=>[s.id,s]));
  const rects=shapes.map(s=>({id:s.id,x:s.x-clearance,y:s.y-clearance,width:s.width+2*clearance,height:s.height+2*clearance}));
  const incident=new Map();
  for(const e of edges)for(const id of [e.source,e.target]){const rows=incident.get(id)||[];rows.push(e.id);incident.set(id,rows);}
  const xs=new Set(),ys=new Set(),ports=new Map();
  const add=p=>{xs.add(p.x);ys.add(p.y);};
  for(const r of rects){xs.add(r.x);xs.add(r.x+r.width);ys.add(r.y);ys.add(r.y+r.height);}
  if(!rects.length)return {routes,failed:edges.map(e=>e.id)};
  xs.add(Math.min(...xs)-44);xs.add(Math.max(...xs)+44);ys.add(Math.min(...ys)-44);ys.add(Math.max(...ys)+44);
  function options(s,e){
    const row=incident.get(s.id)||[],rank=row.indexOf(e.id);
    const frac=s.round||row.length<=1?.5:.23+.54*(rank+1)/(row.length+1);
    const cx=s.x+Math.round(s.width*frac),cy=s.y+Math.round(s.height*frac);
    const midX=s.x+s.width/2,midY=s.y+s.height/2;
    const px=s.round?midX:cx,py=s.round?midY:cy;
    const candidates=[
      {a:{x:s.x,y:py},b:{x:s.x-clearance,y:py},dir:0,dx:-1,dy:0},
      {a:{x:s.x+s.width,y:py},b:{x:s.x+s.width+clearance,y:py},dir:0,dx:1,dy:0},
      {a:{x:px,y:s.y},b:{x:px,y:s.y-clearance},dir:1,dx:0,dy:-1},
      {a:{x:px,y:s.y+s.height},b:{x:px,y:s.y+s.height+clearance},dir:1,dx:0,dy:1}
    ].filter(p=>!rects.some(r=>r.id!==s.id&&segmentHits(p.a,p.b,r)));
    for(const p of candidates)add(p.b);
    return candidates;
  }
  for(const e of edges){
    const s=byId.get(e.source),t=byId.get(e.target);
    if(s&&t&&s!==t)ports.set(e.id,{s:options(s,e),t:options(t,e),source:s,target:t});
  }
  const X=[...xs].sort((a,b)=>a-b),Y=[...ys].sort((a,b)=>a-b),W=X.length,H=Y.length,N=W*H;
  if(N>260000)return {routes,failed:edges.map(e=>e.id)};
  const xi=new Map(X.map((v,i)=>[v,i])),yi=new Map(Y.map((v,i)=>[v,i]));
  const idx=p=>yi.get(p.y)*W+xi.get(p.x),point=i=>({x:X[i%W],y:Y[Math.floor(i/W)]});
  const bh=new Uint8Array(N),bv=new Uint8Array(N),uh=new Uint16Array(N),uv=new Uint16Array(N);
  // Mark the blocked segments of the rectilinear grid without sampling along an edge.
  for(const r of rects){
    const x0=xi.get(r.x),x1=xi.get(r.x+r.width),y0=yi.get(r.y),y1=yi.get(r.y+r.height);
    for(let y=y0+1;y<y1;y++)for(let x=x0;x<x1;x++)bh[y*W+x]=1;
    for(let x=x0+1;x<x1;x++)for(let y=y0;y<y1;y++)bv[y*W+x]=1;
  }
  function heapPush(h,item){let i=h.length;h.push(item);while(i){const p=(i-1)>>1;if(h[p][0]<=item[0])break;h[i]=h[p];i=p;}h[i]=item;}
  function heapPop(h){const first=h[0],last=h.pop();if(h.length){let i=0;while(i*2+1<h.length){let a=i*2+1;if(a+1<h.length&&h[a+1][0]<h[a][0])a++;if(h[a][0]>=last[0])break;h[i]=h[a];i=a;}h[i]=last;}return first;}
  function find(pack){
    if(!pack||!pack.s.length||!pack.t.length)return null;
    const {source:s,target:t}=pack;
    const targets=new Map();for(const p of pack.t){const i=idx(p.b);const list=targets.get(i)||[];list.push(p);targets.set(i,list);}
    const endPoints=pack.t.map(p=>p.b);
    const dx=t.x+t.width/2-s.x-s.width/2,dy=t.y+t.height/2-s.y-s.height/2;
    // Prefer facing ports, but never override obstacle constraints.
    const penalty=(p,target)=>((p.dx*(target?-dx:dx)+p.dy*(target?-dy:dy))<0?35:0);
    const dist=new Float64Array(N*2);dist.fill(Infinity);
    const prev=new Int32Array(N*2);prev.fill(-1);
    const initial=new Map(),heap=[];
    const heuristic=i=>{const p=point(i);let best=Infinity;for(const q of endPoints)best=Math.min(best,Math.abs(p.x-q.x)+Math.abs(p.y-q.y));return best;};
    for(const p of pack.s){const i=idx(p.b),state=i*2+p.dir,g=clearance+penalty(p,false);if(g<dist[state]){dist[state]=g;initial.set(state,p);heapPush(heap,[g+heuristic(i),state,g]);}}
    let best=Infinity,finish=-1,finishPort=null;
    while(heap.length){
      const [f,state,g]=heapPop(heap);if(g!==dist[state])continue;if(f>=best)break;
      const i=state>>1,d=state&1,x=i%W,y=Math.floor(i/W);
      for(const p of targets.get(i)||[]){const total=g+clearance+penalty(p,true)+(d===p.dir?0:30);if(total<best){best=total;finish=state;finishPort=p;}}
      const next=[];
      if(x+1<W&&!bh[i])next.push([i+1,0,X[x+1]-X[x],uh[i]]);
      if(x>0&&!bh[i-1])next.push([i-1,0,X[x]-X[x-1],uh[i-1]]);
      if(y+1<H&&!bv[i])next.push([i+W,1,Y[y+1]-Y[y],uv[i]]);
      if(y>0&&!bv[i-W])next.push([i-W,1,Y[y]-Y[y-1],uv[i-W]]);
      for(const [j,dir,length,used] of next){
        // Reusing a prior line is expensive; crossings are allowed but discouraged.
        const perpendicular=dir===0?(uv[j]+(j>=W?uv[j-W]:0)):(uh[j]+(j%W?uh[j-1]:0));
        const score=g+length+(dir===d?0:30)+(used?length*6+28*used:0)+(perpendicular?12:0);
        const ns=j*2+dir;if(score<dist[ns]){dist[ns]=score;prev[ns]=state;heapPush(heap,[score+heuristic(j),ns,score]);}
      }
    }
    if(finish<0)return null;
    const path=[];let state=finish;
    while(state!==-1){path.push(state>>1);if(prev[state]===-1)break;state=prev[state];}
    const startPort=initial.get(state);if(!startPort||!finishPort)return null;
    path.reverse();
    const points=simplify([startPort.a,...path.map(point),finishPort.a]);
    // Fail closed on any non-orthogonal segment or intersection with a non-endpoint shape.
    if(points.length<2||points.some((p,i)=>i>0&&shapes.some(r=>r.id!==s.id&&r.id!==t.id&&segmentHits(points[i-1],p,r))))return null;
    for(let k=1;k<path.length;k++){const a=path[k-1],b=path[k];if(Math.abs(a-b)===1)uh[Math.min(a,b)]++;else if(Math.abs(a-b)===W)uv[Math.min(a,b)]++;}
    return points;
  }
  for(const e of edges){const p=find(ports.get(e.id));if(p)Object.defineProperty(routes,e.id,{value:p,enumerable:true,configurable:true,writable:true});else failed.push(e.id);}
  return {routes,failed};
}

function labelPosition(points,width,height,obstacles,allPaths){
  const overlap=(a,b)=>a.x<b.x+b.width&&a.x+a.width>b.x&&a.y<b.y+b.height&&a.y+a.height>b.y;
  const candidates=[];
  for(let i=1;i<points.length;i++){
    const a=points[i-1],b=points[i],len=Math.abs(a.x-b.x)+Math.abs(a.y-b.y);
    for(const t of [.5,.3,.7,.15,.85]){
      const x=a.x+(b.x-a.x)*t,y=a.y+(b.y-a.y)*t;
      if(a.y===b.y){candidates.push({x:x-width/2,y:y-height-6,width,height,score:len+15},{x:x-width/2,y:y+6,width,height,score:len+10});}
      else candidates.push({x:x+7,y:y-height/2,width,height,score:len},{x:x-width-7,y:y-height/2,width,height,score:len-5});
    }
  }
  candidates.sort((a,b)=>b.score-a.score);
  const clear=candidates.filter(r=>!obstacles.some(o=>overlap(r,o)));
  return clear.find(r=>!allPaths.some(path=>path.some((p,i)=>i>0&&segmentHits(path[i-1],p,r))))??clear[0]??null;
}

export {segmentHits,routeOrthogonal,labelPosition};
