import {decisionXml} from "./formal";
import {useState} from "react";
import type {Frame,Vertex} from "./product-network";
import type {AuthoringConnection} from "./authoring-api";
import {type Evaluation,evaluateProduct} from "./runtime-api";
import {type Spec,save} from "./model";
import {errorText} from "../api";

export function RuleRunner({connection,id,f,n,s}:{connection:AuthoringConnection;id:string;f:Frame;n:Vertex;s:Spec}){
 const [input,change]=useState(()=>s.domains.map((values,i)=>i===0&&s.initial?s.initial:values[0]));
 const [lang,language]=useState("java"),[result,show]=useState<Evaluation>(),[error,fail]=useState(""),[busy,wait]=useState(false);
 async function run(){
  wait(true);show(undefined);fail("");
  try{
   const r=await evaluateProduct(connection,id,f.version,f.head,n.key,input,lang);
   if(r.head!==f.head||r.sha!==n.sha||r.key!==n.key)throw Error();
   for(const [name,text] of Object.entries(r.files)){
    const bytes=await crypto.subtle.digest("SHA-256",new TextEncoder().encode(text));
    const hash=Array.from(new Uint8Array(bytes),b=>b.toString(16).padStart(2,"0")).join("");
    if(r.hashes[name]!==hash)throw Error();
   }
   show(r);
  }catch(e){fail(e instanceof Error&&!e.message?"Не удалось подтвердить версию или целостность файлов.":errorText(e));}
  finally{wait(false);}
 }
 if(f.stale[n.key])return <p>Перед исполнением актуализируйте зависимости.</p>;
 return <fieldset><legend>Проверить правило · v{n.version}</legend>
  {s.initial&&<details><summary>Переходы по состояниям</summary>
   <div className="formal-flow"><div>{input[0]}</div><div>{input[1]}</div><div>{s.rows.find(r=>r[0]===input[0]&&r[1]===input[1])?.[2]}</div></div></details>}
  <button type="button" onClick={()=>save(decisionXml(n.title,s.fields,s.rows),n.id+".dmn")}>Скачать таблицу DMN</button>
  <div className="pn-tools">{s.fields.map((field,i)=><label key={i}>{field} <select disabled={busy} value={input[i]}
   onChange={e=>{change(input.map((v,j)=>i===j?e.target.value:v));show(undefined);}}>
   {s.domains[i].map(v=><option key={v}>{v}</option>)}</select></label>)}
   <select aria-label="Язык кода" disabled={busy} value={lang} onChange={e=>{language(e.target.value);show(undefined);}}>
    <option value="java">Java 21</option><option value="javascript">JavaScript</option>
   </select>
   <button disabled={busy} onClick={run}>Выполнить правило</button>
  </div>
  {error&&<p role="alert">{error}</p>}
  {result&&<>
   <p role="status">Результат · <b>{result.output}</b> · комбинаций {result.combinations} · проверено примеров {result.examples}</p>
   {s.initial&&<button onClick={()=>{change([result.output,input[1]]);show(undefined);}}>Продолжить из состояния «{result.output}»</button>}
   <p>Исходники и тесты сформированы. Для проверки реализации запустите тесты отдельно.</p>
   {Object.entries(result.files).map(([name,text])=><details key={name}><summary>{name}</summary>
    <button onClick={()=>save(text,name)}>Скачать {name}</button><small> SHA-256 · {result.hashes[name]}</small><pre>{text}</pre>
   </details>)}
  </>}
 </fieldset>;
}
