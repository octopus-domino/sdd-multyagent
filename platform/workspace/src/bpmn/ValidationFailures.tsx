import {requiredMessage} from "./architecture-model";
import type {ArtifactRevisionView} from "./runtime-api";

type Receipt={status?:string;checks?:{ruleId?:string;status?:string;location?:string;message?:string}[]};

export function revisionReceipt(view:ArtifactRevisionView):Receipt|undefined{
 const control=view.controls.filter(c=>c.kind==="artifact.validate").sort((a,b)=>b.sequence-a.sequence)[0];
 const receipt=control?.evidence.receipt;
 if(receipt&&typeof receipt==="object"&&"artifactSha256" in receipt&&receipt.artifactSha256===view.revision.sha256)
  return receipt as Receipt;
 return view.status==="VALIDATION_FAILED"?{status:"UNKNOWN"}:undefined;
}

export function ValidationFailures({receipt,raw}:{receipt?:Receipt;raw?:string}){
 if(!receipt||receipt.status==="PASS")return null;
 const issues=Array.isArray(receipt.checks)?receipt.checks.filter(r=>["FAIL","ERROR","NOT_RUN"].includes(r.status??"")):[];
 const technical=receipt.status==="ERROR"||issues.some(i=>i.status==="ERROR");
 return <section className="artifact-document" role="status">
  <h3>{technical?"Сбой автоматической проверки":receipt.status==="FAIL"?"Редакция не прошла проверку":"Проверка не подтверждена"}</h3>
  {technical&&<p>Проверьте работу валидатора перед отправкой документа на доработку.</p>}
  {!issues.length&&<p>В сохранённом отчёте нет подробностей.</p>}
  {issues.map((r,i)=><div className="review-remark" key={i}>
    <strong>{r.ruleId} · {r.status}</strong> {r.location&&<code className="wrap">{r.location}</code>}
    <p>{r.ruleId==="SCHEMA-required"?requiredMessage(raw,r.location)??r.message:r.ruleId==="SCHEMA-maxLength"&&r.location?.endsWith("/statement")?"Превышен лимит формулировки в 1500 символов.":r.message}</p>
  </div>)}
 </section>;
}
