import {browserFile,inspectBrowserSuite} from "./browser-suite";
import {missingRefs} from "./api-references";
import {parseArtifact} from "./artifact-document";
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
 const refs=raw&&issues.some(i=>i.ruleId==="invalid-ref")?missingRefs(parseArtifact(raw)?.files["openapi.json"]):[];
 const file=raw&&issues.some(i=>i.ruleId==="UI-SUITE")?parseArtifact(raw)?.files[browserFile]:undefined;
 const ui=file!==undefined?inspectBrowserSuite(file):null;
 const technical=receipt.status==="ERROR"||issues.some(i=>i.status==="ERROR");
 return <section className="artifact-document" role="status">
  <h3>{technical?"Сбой автоматической проверки":receipt.status==="FAIL"?"Редакция не прошла проверку":"Проверка не подтверждена"}</h3>
  {technical&&<p>Проверьте работу валидатора перед отправкой документа на доработку.</p>}
  {!issues.length&&<p>В сохранённом отчёте нет подробностей.</p>}
  {ui&&<div className="review-remark">
   <strong>UI-SUITE · {browserFile} · Сценариев {ui.count}</strong>
   {ui.groups.length>0&&<p>В cases все сценарии должны идти одним списком. При выравнивании порядок и шаги сохраняются.</p>}
   <ul>{[...ui.groups,...ui.issues].map((line,i)=><li className="wrap" key={i}>{line}</li>)}</ul>
   {!ui.groups.length&&!ui.issues.length&&<p>Проверьте повторяющиеся ключи JSON и исходный отчёт валидатора.</p>}
  </div>}
  {refs.length>0&&<div className="review-remark">
   <strong>Не найдены цели ссылок в openapi.json · {refs.length}</strong>
   {refs.map(({ref,uses})=><div key={ref}><code className="wrap">{ref}</code>
    <ul>{uses.map((where,i)=><li className="wrap" key={i}>{where}</li>)}</ul></div>)}
   <details><summary>Строки отчёта Spectral</summary>
    {issues.filter(i=>i.ruleId==="invalid-ref").map((i,n)=><div key={n}>{i.location} · {i.status}</div>)}
   </details>
  </div>}
  {issues.some(i=>i.ruleId==="oas3-valid-media-example")&&<div className="review-remark">
   <strong>Примеры запросов или ответов не соответствуют схеме OpenAPI</strong>
   <p>Проверьте обязательные поля, типы значений и ограничения для каждого примера. Невалидный ввод относится к негативным тестам.</p>
   <details><summary>Строки отчёта Spectral · oas3-valid-media-example</summary>
   {issues.filter(i=>i.ruleId==="oas3-valid-media-example").map((i,n)=><div key={n}>{i.location} · {i.status}</div>)}</details>
  </div>}
  {issues.filter(i=>(!ui||i.ruleId!=="UI-SUITE")&&i.ruleId!=="oas3-valid-media-example"&&(!refs.length||i.ruleId!=="invalid-ref")).map((r,i)=><div className="review-remark" key={i}>
    <strong>{r.ruleId} · {r.status}</strong> {r.location&&<code className="wrap">{r.location}</code>}
    <p>{r.ruleId==="SCHEMA-required"?requiredMessage(raw,r.location)??r.message:r.ruleId==="SCHEMA-maxLength"&&r.location?.endsWith("/statement")?"Превышен лимит формулировки в 1500 символов.":r.message}</p>
  </div>)}
 </section>;
}
