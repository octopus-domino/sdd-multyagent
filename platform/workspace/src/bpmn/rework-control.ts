import type {Work} from "./runtime-api";
import {parseArtifact,documentDiff} from "./artifact-document.ts";

export type Operation={offset?:number;newOffset?:number;removed?:number;inserted?:number;pointer?:string;fromDraft?:boolean;fix?:string};
export type Transfer={existing:boolean;files?:number;chunks?:number;sections?:number;textEdits?:number;replacements?:number;ops?:Operation[];more?:boolean;unfinished?:boolean};
export type TransferAudit={
 retry?:{retained:number;replaced:number;omitted:number;pending:number};
 restored:number;importedFrom?:string;converted?:number;fragments?:number;recovered?:string[];pending?:number;
 checklist?:{id:string;target:string;status?:string}[];issues:number;delivered?:number;answered:number;pages?:number;read?:number;
 edits:number;full:number;created:number;bytes:number;equivalent?:number;open?:number;
 fields?:number;nodes?:number;paths:Record<string,Transfer>;technical?:boolean;
};
export function recorded(w:Work){
 const meta=w.result._sdd as {inference?:{rework?:{transfers?:TransferAudit}}}|undefined;
 return meta?.inference?.rework?.transfers;
}
export function changes(w:Work){
 const source=w.inputs.previousRevision??w.inputs.artifact;
 const result=w.result.artifact;
 if(typeof source!=="string"||typeof result!=="string")return null;
 const a=parseArtifact(source),b=parseArtifact(result);
 return a&&b&&a.stepId===b.stepId?documentDiff(a,b):null;
}
export function saving(audit:TransferAudit){
 return audit.equivalent&&audit.equivalent>0?Math.round((1-audit.bytes/audit.equivalent)*1000)/10:null;
}
export function formats(path:Transfer){
 const names=["textEdits","replacements","files","chunks","sections"] as const;
 return names.filter(key=>path[key]).map(key=>key+" × "+path[key]).join(" · ")||"fixes";
}

export type Line={kind:"add"|"delete"|"same";left?:number;right?:number;text:string};
// Preserve line endings for comparison. Bound the alignment table even for generated files.
export function diffLines(before:string,after:string):Line[]{
 const a=before.match(/[^\n]*\n|[^\n]+$/g)??[],b=after.match(/[^\n]*\n|[^\n]+$/g)??[];
 const out:Line[]=[];
 let i=0,j=0,m=a.length,n=b.length;
 const same=()=>out.push({kind:"same",text:a[i],left:++i,right:++j});
 const remove=()=>out.push({kind:"delete",text:a[i],left:++i});
 const add=()=>out.push({kind:"add",text:b[j],right:++j});
 while(i<m&&j<n&&a[i]===b[j])same();
 while(m>i&&n>j&&a[m-1]===b[n-1]){m--;n--;}
 const width=n-j+1,first=i,second=j;
 if((m-i+1)*width<=1_000_000&&m>i&&n>j){
  const cell=(x:number,y:number)=>(x-first)*width+y-second;
  const counts=new Uint32Array((m-first+1)*width);
  for(let x=m-1;x>=first;x--)for(let y=n-1;y>=second;y--)
   counts[cell(x,y)]=a[x]===b[y]?1+counts[cell(x+1,y+1)]:Math.max(counts[cell(x+1,y)],counts[cell(x,y+1)]);
  while(i<m&&j<n){
   if(a[i]===b[j])same();
   else if(counts[cell(i+1,j)]>=counts[cell(i,j+1)])remove();
   else add();
  }
 }else{
  // Large files use forward anchors. Do not lose or reorder lines on either side.
  const next=new Map<string,number>();
  for(let y=n-1;y>=j;y--)next.set(b[y],y);
  while(i<m&&j<n){
   if(a[i]===b[j]){same();continue;}
   const at=next.get(a[i]);
   if(at!=null&&at>=j&&at-j<64){while(j<at)add();same();}
   else remove();
  }
 }
 while(i<m)remove();
 while(j<n)add();
 while(i<a.length)same();
 return out;
}
export function hunks(lines:Line[]){
 const result:Line[][]=[];
 let end=0;
 for(let i=0;i<lines.length;i++)if(lines[i].kind!=="same"){
  const start=Math.max(0,i-2),limit=Math.min(i+3,lines.length);
  if(!result.length||start>end)result.push([]);
  result[result.length-1].push(...lines.slice(Math.max(start,end),limit));
  end=limit;
 }
 return result;
}

export function exactEdit(op:Operation,before:unknown,after:unknown){
 if(typeof before!=="string"||typeof after!=="string"||op.offset==null||op.newOffset==null||op.removed==null||op.inserted==null)return null;
 if(op.offset<0||op.newOffset<0||op.offset+op.removed>before.length||op.newOffset+op.inserted>after.length)return null;
 return {before:before.slice(op.offset,op.offset+op.removed),after:after.slice(op.newOffset,op.newOffset+op.inserted)};
}
