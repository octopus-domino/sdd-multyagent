import {useState} from "react";
import {ArtifactDiff} from "./ArtifactReview";
import type {Work} from "./runtime-api";

type Ticket={actor:string;stage:string;challenge:string;openedAt:string};
export type SignedPacket={inputSha256:string;artifact:string;base:string;head:string;issued:number;signature:string;externalRef?:string;externalIssued?:number;externalSignature?:string};

export function GitHandoff({work,run,team,busy,start,accept,external,pending,onReady}:{
 external?:boolean;pending?:boolean;onReady:(packet?:SignedPacket)=>void;
 work:Work;run:string;team:string;busy:boolean;start:()=>void;
 accept:(data:SignedPacket,feedback:string)=>void
}){
 const ticket=work.result.handoff as Ticket|undefined;
 const [packet,setPacket]=useState<SignedPacket>();
 const [reason,setReason]=useState("");
 const [error,setError]=useState("");
 const raw=String(work.inputs.artifact);
 function download(){
   const data={team,run,task:work.taskId,inputSha256:work.inputSha256,...ticket,artifact:raw,externalApproval:!!external};
   const url=URL.createObjectURL(new Blob([JSON.stringify(data)],{type:"application/json"}));
   const link=document.createElement("a");
   link.href=url;
   link.download="handoff-"+work.taskId+".json";
   link.click();
   setTimeout(()=>URL.revokeObjectURL(url),2000);
 }
 async function load(file:File){
   setError(""); setPacket(undefined);onReady();
   try{
     if(file.size>64*1024*1024)throw Error();
     const value=JSON.parse(await file.text());
     const {inputSha256,artifact,base,head,issued,signature}=value;
     if(!ticket||value.challenge!==ticket.challenge||inputSha256!==work.inputSha256||
        typeof artifact!=="string"||!Number.isSafeInteger(issued)||
        [base,head,signature].some(s=>typeof s!=="string")||
        JSON.parse(artifact).stepId!==JSON.parse(raw).stepId)throw Error();
     const {externalRef,externalIssued,externalSignature}=value;
     if(external&&(typeof externalRef!=="string"||!externalRef||!Number.isSafeInteger(externalIssued)||
        typeof externalSignature!=="string"))throw Error();
     const packet={inputSha256,artifact,base,head,issued,signature,...(external?{externalRef,externalIssued,externalSignature}:{})};
     setPacket(packet);onReady(packet);
   }catch{setError("Проверьте файл, этап и версию задания. Ожидается результат CI для этой передачи.");}
 }
 return <details open={!!ticket||external}>
   <summary>{ticket?"Работа передана в Git · ожидается результат CI":"Продолжить работу в Git"}</summary>
   {external&&<p role="status">Для этого шага обязательны внешнее согласование и проверка CI. Обе подписи должны относиться к одной редакции.</p>}
   {!ticket?<><p>После передачи для согласования потребуется подписанная проверка CI. Перед началом сохраните локальные правки отдельно. В файл попадёт исходная редакция.</p>
     <button type="button" disabled={busy} onClick={start}>Передать исходную редакцию</button></>:<>
     <p>Передал {ticket.actor} · {new Date(ticket.openedAt).toLocaleString()}. Для возврата используйте файл CI. Можно вернуть исходную редакцию на доработку.</p>
     <button type="button" onClick={download}>Скачать задание</button>
     <p>Откройте скачанное задание в отдельной рабочей копии через workspace.py. После коммита передайте в CI ссылку review и полный SHA.</p>
     <label>Результат проверки CI<input type="file" accept=".json" disabled={busy}
       onChange={event=>{const f=event.currentTarget.files?.[0];if(f)void load(f);}}/></label>
     {error&&<p role="alert">{error}</p>}
     {packet&&<>
       <p>Подпись проверит сервер при отправке. Срок действия квитанции — 15 минут.</p>
       {packet.externalRef&&<p>Внешнее решение {packet.externalRef} · {new Date(packet.externalIssued!*1000).toLocaleString()}</p>}
       {pending&&<p>Для нерешённых вопросов используйте блок итоговых решений ниже. Для передачи замечаний нужна исходная редакция с подписями.</p>}
       <code>{packet.base.slice(0,12)} → {packet.head.slice(0,12)}</code>
       {packet.artifact===raw?<p>Документ не изменился.</p>:<ArtifactDiff before={raw} after={packet.artifact}/>}
       <label>Комментарий<textarea maxLength={1000} value={reason} onChange={e=>setReason(e.target.value)}/></label>
       <button type="button" disabled={busy||pending} onClick={()=>accept(packet,reason)}>Проверить подпись и согласовать редакцию</button>
     </>}
   </>}
 </details>;
}
