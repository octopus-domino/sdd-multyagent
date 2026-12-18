package org.sdd.orchestrator.bpmn;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** In-process observations only. Never used for billing, lease decisions or checkpoint identity. */
final class ActiveInference {
    private ActiveInference(){}
    record Memory(String mode,boolean connected,int objects,int calls,int reads,int bytes,
                  int reused,int reusedBytes,int omitted,int writes,Set<String> delivered){}
    record Snapshot(String role,String stage,String operation,String taskKey,long seconds,
                    int requestBytes,int limit,Set<String> available,Memory memory){}
    private record Entry(String scope,String role,String stage,String operation,String task,long start,
                         int bytes,int limit,Set<String> stages,MemoryMcp session){
        Snapshot snapshot(){
            return new Snapshot(role,stage,operation,task,(System.nanoTime()-start)/1_000_000_000,
                bytes,limit,stages,session==null?null:session.live());
        }
    }
    private static final Map<UUID,Entry> active=new ConcurrentHashMap<>();
    static Runnable start(UUID dispatch,String scope,String task,String role,String stage,String operation,
                          int bytes,int limit,Set<String> stages,MemoryMcp session){
        if(dispatch==null||scope==null||scope.isBlank())return ()->{};
        var entry=new Entry(scope,role,stage,operation,task,System.nanoTime(),bytes,limit,Set.copyOf(stages),session);
        if(active.putIfAbsent(dispatch,entry)!=null)return ()->{};
        return ()->active.remove(dispatch,entry);
    }
    static List<Snapshot> read(String scope){
        return active.values().stream().filter(e->e.scope.equals(scope))
            .sorted(Comparator.comparingLong(Entry::start)).map(Entry::snapshot).toList();
    }
}
