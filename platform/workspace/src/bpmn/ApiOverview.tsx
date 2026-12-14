import type {ArtifactDocument} from "./artifact-document";

function object(value:unknown):Record<string,unknown>{
 return value&&typeof value==="object"&&!Array.isArray(value)?value as Record<string,unknown>:{};
}
function label(value:unknown){return typeof value==="string"?value:"";}

export function ApiOverview({doc}:{doc:ArtifactDocument}){
 if(doc.stepId!=="api"||!doc.files["openapi.json"])return null;
 let spec:Record<string,unknown>;
 try{spec=object(JSON.parse(doc.files["openapi.json"]));}
 catch{return <p className="notice error">Не удалось прочитать openapi.json. Проверьте синтаксис файла.</p>;}
 const operations=Object.entries(object(spec.paths)).flatMap(([path,item])=>Object.entries(object(item))
  .filter(([method])=>/^(get|post|put|patch|delete|options|head|trace)$/.test(method))
  .map(([method,value])=>({path,method,op:object(value)})));
 if(!operations.length)return null;
 return <section><h3>OpenAPI {label(spec.openapi)}</h3>
  {operations.map(({path,method,op})=>{
   const media=object(object(object(op.requestBody).content)["application/json"]);
   const schema=object(media.schema);
   const ref=label(schema.$ref).match(/^#\/components\/schemas\/([^/]+)$/);
   const body=ref?object(object(object(spec.components).schemas)[ref[1]]):schema;
   const fields=Object.keys(object(body.properties));
   return <article className="requirement-card" key={method+path}>
    <strong className="wrap">{method.toUpperCase()} {path}</strong>
    {!!fields.length&&<p>Поля запроса — {fields.join(", ")}</p>}
    <table><thead><tr><th>HTTP</th><th>Ответ</th></tr></thead><tbody>
     {Object.entries(object(op.responses)).map(([code,response])=><tr key={code}><td>{code}</td>
      <td>{label(object(response).description)||label(object(response).$ref)||"Нет описания"}</td></tr>)}
    </tbody></table>
   </article>;
  })}
 </section>;
}
