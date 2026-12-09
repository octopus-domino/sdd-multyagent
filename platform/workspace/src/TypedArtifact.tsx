import {SafeMarkdown} from "./Artifacts";
import type {Draft} from "./types";

/** Только типизированное отображение проверенного JSON; текст и файлы не исполняются. */
export function TypedArtifact({draft}:{draft:Draft}){
  if(draft.validation?.status!=="PASS")return <pre>{draft.content}</pre>;
  try {
    const data=JSON.parse(draft.content);
    if(data.schemaVersion!=="1.0"||!Array.isArray(data.nodes)||typeof data.files!=="object")return <pre>{draft.content}</pre>;
    return <><h2>{data.title}</h2><SafeMarkdown content={data.summary}/>
      <h3>Инженерные объекты и связи</h3>
      {data.nodes.map((node:{id:string;kind:string;title:string;statement:string;links:string[];operationId?:string;file?:string})=>
        <article className="note" key={node.id}><div className="note-header"><strong>{node.id} · {node.title}</strong><span>{node.kind}</span></div>
          <SafeMarkdown content={node.statement}/><p className="tiny muted">Связи: {node.links.join(", ")||"—"}</p>{node.operationId&&<p className="tiny">Операция: {node.operationId}</p>}{node.file&&<p className="mono wrap">{node.file}</p>}</article>)}
      {Object.entries(data.files).map(([name,value])=><details className="source-item" key={name}><summary className="mono wrap">{name}</summary><pre>{String(value)}</pre></details>)}
    </>;
  }catch{return <pre>{draft.content}</pre>;}
}
