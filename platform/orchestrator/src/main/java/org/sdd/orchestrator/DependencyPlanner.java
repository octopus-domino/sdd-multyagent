package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Server-side dependency closure; never trust a client-supplied list of reusable artifacts. */
final class DependencyPlanner {
    private DependencyPlanner() {}
    static Set<String> independent(Workflow.Run run,String target,ObjectMapper mapper) {
        if(run.graphVersion()!=2)return Set.of();
        Map<String,Set<String>> dependencies=new LinkedHashMap<>();
        for(var step:Workflow.steps(run))dependencies.put(step.id(),new LinkedHashSet<>(step.inputs()));
        Map<String,String> owners=new HashMap<>();
        Map<String,JsonNode> documents=new LinkedHashMap<>();
        try {
            for(var draft:run.current()) {
                if(draft.validation()==null||!"PASS".equals(draft.validation().status())
                        ||!Workflow.hash(draft.content()).equals(draft.sha256()))return Set.of();
                var doc=mapper.readTree(draft.content());
                if(!doc.path("nodes").isArray()||!dependencies.containsKey(draft.stepId()))return Set.of();
                documents.put(draft.stepId(),doc);
                for(var node:doc.path("nodes"))if(owners.putIfAbsent(node.path("id").asText(),draft.stepId())!=null)return Set.of();
            }
            for(var entry:documents.entrySet())for(var node:entry.getValue().path("nodes"))for(var link:node.path("links")) {
                String owner=owners.get(link.asText());
                if(owner==null)return Set.of();
                if(!owner.equals(entry.getKey()))dependencies.get(entry.getKey()).add(owner);
            }
        }catch(Exception invalid){return Set.of();}
        Set<String> affected=new HashSet<>();affected.add(target);
        boolean changed;
        do {
            changed=false;
            for(var entry:dependencies.entrySet())if(!Collections.disjoint(entry.getValue(),affected))
                changed|=affected.add(entry.getKey());
        }while(changed);
        Set<String> independent=new HashSet<>(documents.keySet());
        independent.removeAll(affected);return Set.copyOf(independent);
    }
}
