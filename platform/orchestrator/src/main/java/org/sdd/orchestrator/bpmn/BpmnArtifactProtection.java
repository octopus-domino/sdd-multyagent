package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Preserve exact human-authored edits across model revisions; no prompt-only guarantee. */
public final class BpmnArtifactProtection {
    private BpmnArtifactProtection(){}
    public record Locks(Map<String,JsonNode> fields,Map<String,JsonNode> nodes){
        public Locks {fields=Map.copyOf(fields);nodes=Map.copyOf(nodes);}
        public static Locks empty(){return new Locks(Map.of(),Map.of());}
    }
    private static Map<String,JsonNode> index(JsonNode artifact){
        if(!artifact.isObject()||!artifact.path("nodes").isArray())throw new IllegalArgumentException("artifact nodes");
        Map<String,JsonNode> rows=new LinkedHashMap<>();
        for(JsonNode node:artifact.path("nodes")){
            String id=node.path("id").asText("");
            if(!id.matches("[A-Z][A-Z0-9_]{2,63}")||rows.putIfAbsent(id,node.deepCopy())!=null)throw new IllegalArgumentException("artifact node id");
        }return rows;
    }
    public static Locks edited(JsonNode before,JsonNode after,Locks prior){
        if(!before.path("stepId").equals(after.path("stepId"))||!before.path("schemaVersion").equals(after.path("schemaVersion")))
            throw new IllegalArgumentException("artifact identity");
        var old=index(before);var next=index(after);
        if(!next.keySet().containsAll(old.keySet()))throw new IllegalArgumentException("existing ids must remain");
        Map<String,JsonNode> fields=new LinkedHashMap<>(prior.fields()),nodes=new LinkedHashMap<>(prior.nodes());
        for(String name:List.of("title","summary","files","apiChange"))if(!before.path(name).equals(after.path(name)))fields.put(name,after.path(name).deepCopy());
        next.forEach((id,value)->{
            JsonNode oldValue=old.get(id);
            if(oldValue!=null&&!oldValue.path("kind").equals(value.path("kind")))throw new IllegalArgumentException("node kind changed");
            if(!value.equals(oldValue))nodes.put(id,value.deepCopy());
        });
        return new Locks(fields,nodes);
    }
    public static void verify(JsonNode candidate,Locks locks){
        var actual=index(candidate);
        locks.fields().forEach((field,value)->{if(!value.equals(candidate.path(field)))throw new IllegalArgumentException("protected human field");});
        locks.nodes().forEach((id,value)->{if(!value.equals(actual.get(id)))throw new IllegalArgumentException("protected human node");});
    }
}
