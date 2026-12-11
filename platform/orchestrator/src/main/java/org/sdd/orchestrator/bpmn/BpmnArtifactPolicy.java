package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Versioned mandatory data dependencies and independent controls, not a workflow route. */
public final class BpmnArtifactPolicy {
    public record Rule(List<String> dependsOn,Set<String> requiredRoles){
        public Rule{dependsOn=List.copyOf(dependsOn);requiredRoles=Set.copyOf(requiredRoles);}
    }
    public record Document(int version,Map<String,Rule> rules){}
    private static final BpmnArtifactPolicy CURRENT=load();
    private final Map<String,Rule> rules;
    private final String digest;
    private BpmnArtifactPolicy(Document doc,String digest){
        if(doc.version()!=1||!doc.rules().keySet().equals(BpmnProductOperations.artifactTypes()))throw new IllegalStateException("Artifact policy coverage");
        rules=Map.copyOf(doc.rules());this.digest=digest;
        for(String type:rules.keySet()){
            if(rules.get(type).requiredRoles().isEmpty())throw new IllegalStateException("Missing mandatory control");
            dependencies(type);
        }
    }
    private static BpmnArtifactPolicy load(){
        try(var in=BpmnArtifactPolicy.class.getResourceAsStream("/bpmn-product/artifact-controls.json")){
            if(in==null)throw new IllegalStateException("Artifact policy missing");
            String raw=new String(in.readNBytes(32001),StandardCharsets.UTF_8);
            if(raw.length()>32000)throw new IllegalStateException("Artifact policy too large");
            var mapper=new ObjectMapper();
            return new BpmnArtifactPolicy(mapper.readValue(raw,Document.class),Workflow.hash(raw));
        }catch(Exception invalid){throw new IllegalStateException("Artifact policy invalid",invalid);}
    }
    public static BpmnArtifactPolicy current(){return CURRENT;}
    public String digest(){return digest;}
    public Rule rule(String type){
        Rule rule=rules.get(type);if(rule==null)throw new IllegalArgumentException("Unknown artifact type");return rule;
    }
    /** Ancestors in dependency-first order; deterministic independently of work completion order. */
    public List<String> dependencies(String type){
        LinkedHashSet<String> result=new LinkedHashSet<>();
        visit(type,new HashSet<>(),result);
        result.remove(type);return List.copyOf(result);
    }
    private void visit(String type,Set<String> path,LinkedHashSet<String> result){
        if(result.contains(type))return;
        if(!path.add(type))throw new IllegalStateException("Cyclic artifact dependency policy");
        for(String dependency:rule(type).dependsOn())visit(dependency,path,result);
        path.remove(type);result.add(type);
    }
}
