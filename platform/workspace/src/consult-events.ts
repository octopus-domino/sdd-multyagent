import type {ConsultMeta} from "./types.ts";

/** Разбирает конечное подмножество AG-UI SSE, отвергая неполные и несвязанные ответы. */
export function parseConsultEvents(raw:string,threadId:string,runId:string):{text:string;meta:ConsultMeta} {
  if(raw.length>150000) throw new Error("Event response too large");
  const events=raw.trim().split(/\r?\n\r?\n/).map(block=>{
    if(!block.startsWith("data: ")) throw new Error("Invalid SSE event");
    return JSON.parse(block.slice(6)) as Record<string,unknown>;
  });
  const sequence=["RUN_STARTED","TEXT_MESSAGE_START","TEXT_MESSAGE_CONTENT","TEXT_MESSAGE_END","STATE_SNAPSHOT","RUN_FINISHED"];
  if(events.length!==sequence.length||events.some((event,i)=>event.type!==sequence[i])) throw new Error("Incomplete consultation");
  const [start,message,content,end,state,finish]=events;
  if(start.threadId!==threadId||finish.threadId!==threadId||start.runId!==runId||finish.runId!==runId||
      typeof message.messageId!=="string"||message.role!=="assistant"||content.messageId!==message.messageId||end.messageId!==message.messageId||
      typeof content.delta!=="string"||!content.delta.trim()) throw new Error("Mismatched consultation");
  const meta=state.snapshot as ConsultMeta;
  if(!meta||typeof meta.contextPackageId!=="string"||!Array.isArray(meta.sources)||
      typeof meta.modelRevision!=="string"||typeof meta.modelSha256!=="string"||
      !/^[a-f0-9]{64}$/.test(meta.modelSha256)||typeof meta.contractSha256!=="string") throw new Error("Missing consultation provenance");
  return {text:content.delta,meta};
}
