package org.sdd.orchestrator.bpmn;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.sdd.common.CodexTiming;

/** Progress is local to the live worker. Draft and attempt evidence are stored independently. */
final class AgentTiming {
    private AgentTiming(){}
    static CodexTiming read(Map<String,String> policy,String stage){
        int idle=Integer.parseInt(policy.getOrDefault("idleSeconds","300"));
        if(!Set.of(120,180,240,300,450,600,900).contains(idle))throw new IllegalArgumentException("idleSeconds");
        int hard=600;
        var seen=new HashSet<String>();
        if(policy.containsKey("stageTimeouts"))for(String pair:policy.get("stageTimeouts").split(",",-1)){
            String[] parts=pair.split("=",-1);
            if(parts.length!=2||!BpmnProductOperations.artifactTypes().contains(parts[0])||!seen.add(parts[0]))
                throw new IllegalArgumentException("stageTimeouts");
            int value=Integer.parseInt(parts[1]);
            if(!Set.of(180,300,450,600,900).contains(value))throw new IllegalArgumentException("stageTimeouts");
            if(stage.equals(parts[0]))hard=value;
        }
        return new CodexTiming(hard,Math.min(idle,hard));
    }
    record Key(String scope,String team,UUID run,String task){}
    record Progress(int elapsed,int hard,int idle,com.fasterxml.jackson.databind.JsonNode rework){}
    private static final class Running implements Runnable {
        final long start=System.nanoTime();
        final Key key;
        final CodexTiming timing;
        volatile java.util.function.Supplier<com.fasterxml.jackson.databind.JsonNode> rework;
        Running(Key key,CodexTiming timing){this.key=key;this.timing=timing;}
        public void run(){LIVE.remove(key,this);}
    }
    static void observe(Runnable stop,java.util.function.Supplier<com.fasterxml.jackson.databind.JsonNode> source){
        if(stop instanceof Running running)running.rework=source;
    }
    private static final Map<Key,Running> LIVE=new ConcurrentHashMap<>();
    static Runnable start(Key key,CodexTiming timing){
        if(key.task()==null)return ()->{};
        var entry=new Running(key,timing);
        LIVE.put(key,entry);
        return entry;
    }
    static Progress progress(Key key){
        var entry=LIVE.get(key);
        return entry==null?null:new Progress((int)((System.nanoTime()-entry.start)/1_000_000_000L),entry.timing.hard(),entry.timing.idle(),
            entry.rework==null?null:entry.rework.get());
    }
}
