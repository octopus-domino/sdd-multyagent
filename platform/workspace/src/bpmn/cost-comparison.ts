export type StageValue={stage:string;calls:number;tokens:number;unknown:number};
function index(rows:StageValue[]){
 const result=new Map<string,StageValue>();
 if(!Array.isArray(rows)||!rows.length)throw Error();
 for(const r of rows){
   if(typeof r.stage!=="string"||!r.stage||result.has(r.stage)||
      [r.calls,r.tokens,r.unknown].some(n=>!Number.isSafeInteger(n)||n<0)||r.unknown>r.calls)throw Error();
   result.set(r.stage,r);
 }
 return result;
}
export function compareStages(current:StageValue[],reference:StageValue[]){
 const a=index(current),b=index(reference);
 return [...new Set([...a.keys(),...b.keys()])].map(stage=>{
   const row=a.get(stage),ref=b.get(stage);
   const delta=row&&ref&&row.calls&&ref.calls&&!row.unknown&&!ref.unknown?row.tokens-ref.tokens:null;
   return {stage,before:ref?.tokens,current:row?.tokens,delta};
 });
}
