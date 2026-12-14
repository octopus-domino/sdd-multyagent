package org.sdd.orchestrator.bpmn;

import java.time.Instant;
import java.util.*;

/** One PostgreSQL work order owns its append-only external effect history across claim leases. */
interface EffectJournal {
    record Event(String operation,String phase,String reference,String actor,String at){}
    List<Event> events();
    void append(UUID operation,String phase,String reference);
    default String last(UUID operation,String phase){
        var rows=events();
        for(int i=rows.size()-1;i>=0;i--){
            Event e=rows.get(i);
            if(operation.toString().equals(e.operation())&&phase.equals(e.phase()))return e.reference();
        }
        return "";
    }
    default boolean seen(UUID operation,String phase){return !last(operation,phase).isEmpty();}
    static Event event(UUID operation,String phase,String ref,String actor){
        return new Event(operation.toString(),phase,ref,actor,Instant.now().toString());
    }
    static List<?> rows(Map<String,Object> result){
        return result.get("_sdd") instanceof Map<?,?> m&&m.get("effects") instanceof List<?> rows?rows:List.of();
    }
    static Map<String,Object> preserve(Map<String,Object> result,Map<String,Object> evidence){
        if(rows(result).isEmpty())return evidence;
        var merged=new LinkedHashMap<>(evidence);merged.put("effects",rows(result));return merged;
    }
    EffectJournal NONE=new EffectJournal(){
        public List<Event> events(){return List.of();}
        public void append(UUID operation,String phase,String reference){}
    };
}
