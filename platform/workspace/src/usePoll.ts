import {useEffect,useState} from "react";
import {api,errorText} from "./api";

/** Последовательный опрос: запросы не перекрываются, старые ответы после смены истории игнорируются. */
export function usePoll<T>(token:string,path:string,refresh:number,delay=6000) {
  const [data,setData]=useState<T|null>(null);
  const [error,setError]=useState("");
  useEffect(()=>{
    let stopped=false;
    let timer:ReturnType<typeof setTimeout>;
    const abort=new AbortController();
    setData(null);setError("");
    async function tick(){
      try {
        const value=await api<T>(token,path,undefined,abort.signal);
        if(!stopped){setData(value);setError("");}
      } catch(e) {
        if(!stopped){setData(null);setError(errorText(e));}
      } finally {
        if(!stopped) timer=setTimeout(tick,delay);
      }
    }
    void tick();
    return ()=>{stopped=true;abort.abort();clearTimeout(timer);};
  },[token,path,refresh,delay]);
  return {data,error};
}
