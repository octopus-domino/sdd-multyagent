import {useState} from "react";
import {SafeMarkdown} from "../Artifacts";
import {errorText} from "../api";
import type {AuthoringConnection} from "./authoring-api";
import * as R from "./runtime-api";

export function OpenSpecPreview({connection,runId,taskId}:{connection:AuthoringConnection;runId:string;taskId:string}){
 const [data,setData]=useState<R.OpenSpecPreview|null>(null),[busy,setBusy]=useState(false),[error,setError]=useState("");
 async function open(){if(data){setData(null);return;}setBusy(true);setError("");try{setData(await R.openSpecPreview(connection,runId,taskId));}catch(e){setError(errorText(e));}finally{setBusy(false);}}
 return <section className="artifact-openspec"><button disabled={busy} onClick={()=>void open()}>{busy?"Загрузка…":data?"Скрыть OpenSpec":"Открыть представление OpenSpec"}</button>
 {error&&<p className="notice error" role="alert">{error}</p>}
 {data&&<div className="artifact-document"><span className="eyebrow">OpenSpec · spec.md</span><p className="muted tiny">Предпросмотр точного сохранённого документа, не включает несохранённые правки и не означает утверждение. Change: {data.changeId}</p><SafeMarkdown content={data.markdown}/><details className="artifact-technical"><summary>Привязка к исходной редакции</summary><code>{data.sha256}</code></details></div>}</section>;
}
