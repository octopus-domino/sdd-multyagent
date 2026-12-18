export type LoadStep={low:number;high:number;human:boolean;unit:number};
export const limits={
 runs:[1,32,4],gpu:[1,16,1],people:[1,32,2],seconds:[1,3600,60],
 minutes:[1,480,10],service:[1,3600,2],failure:[0,100,2],retries:[0,6,1]
} as const;
export type Capacity={ [K in keyof typeof limits]:number };
export const defaults=Object.fromEntries(Object.entries(limits).map(([k,v])=>[k,v[2]])) as Capacity;

// Discrete events in order of readiness. Each page and retry rejoins the same FIFO.
// Equal timestamps retain insertion order. No connection to live jobs or model services.
export function simulateCapacity(plan:LoadStep[],c:Capacity,bound:"low"|"high",seed=8128){
 for(const [k,[min,max]] of Object.entries(limits)){
  const value=c[k as keyof Capacity];
  if(!Number.isInteger(value)||value<min||value>max)throw Error("capacity");
 }
 const events=plan.reduce((sum,s)=>sum+Math.max(1,s[bound]*(1+c.retries)),0)*c.runs;
 if(!Number.isSafeInteger(events)||events>100000||plan.some(s=>!Number.isSafeInteger(s[bound])||s[bound]<0||
    !Number.isSafeInteger(s.unit)||s.unit<0||s.unit>1e9))throw Error("size");
 const gpu=Array<number>(c.gpu).fill(0),humans=Array<number>(c.people).fill(0);
 let state=seed>>>0;
 const draw=()=>((state=(Math.imul(state,1664525)+1013904223)>>>0)/4294967296);
 const samples:{end:number;waitGpu:number;waitHuman:number;failed:number;tokens:number;calls:number}[]=[];
 for(let trial=0;trial<64;trial++){
  gpu.fill(0);humans.fill(0);
  const queue=Array.from({length:c.runs},()=>({time:0,index:0,page:0,attempt:0}));
  let end=0,waitGpu=0,waitHuman=0,failed=0,tokens=0,calls=0;
  while(queue.length){
   const run=queue.shift()!,step=plan[run.index];
   if(!step)continue;
   const pool=step.human?humans:step[bound]?gpu:null;
   if(pool){
    const slot=pool.indexOf(Math.min(...pool));
    const delay=Math.max(0,pool[slot]-run.time);
    if(step.human)waitHuman+=delay;else waitGpu+=delay;
    run.time+=delay+(step.human?60*c.minutes:c.seconds);
    pool[slot]=run.time;
   }else run.time+=c.service;
   end=Math.max(end,run.time);
   if(pool===gpu){
    tokens+=step.unit;calls++;
    if(draw()*100<c.failure){
     if(++run.attempt>c.retries){failed++;continue;}
    }else{
     run.attempt=0;
     if(++run.page===step[bound]){run.index++;run.page=0;}
    }
   }else run.index++;
   if(run.index===plan.length)continue;
   const at=queue.findIndex(e=>e.time>run.time);
   queue.splice(at<0?queue.length:at,0,run);
  }
  samples.push({end,waitGpu,waitHuman,failed,tokens,calls});
 }
 const p90=(key:keyof typeof samples[number])=>samples.map(s=>s[key]).sort((a,b)=>a-b)[57];
 return {end:p90("end"),waitGpu:p90("waitGpu"),waitHuman:p90("waitHuman"),calls:p90("calls"),
  tokens:p90("tokens"),stopped:samples.reduce((n,s)=>n+s.failed,0),runs:c.runs*samples.length};
}
