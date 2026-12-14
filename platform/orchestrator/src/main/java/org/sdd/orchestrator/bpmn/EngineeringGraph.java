package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** One material revision only. Cross-document references are resolved by the caller against pinned dependencies. */
final class EngineeringGraph {
    private EngineeringGraph() {}
    private static Set<String> traverse(Map<String, Set<String>> edges, Collection<String> roots) {
        Set<String> visited=new LinkedHashSet<>(roots);
        var queue=new ArrayDeque<>(visited);
        while(!queue.isEmpty())
            for(String next:edges.getOrDefault(queue.removeFirst(),Set.of()))
                if(visited.add(next))queue.addLast(next);
        return visited;
    }

    /** Local impact travels from a changed prerequisite to its consumers, within the BPMN scope. */
    static Set<String> impacted(JsonNode doc,Set<String> scope,Collection<String> changes){
        Map<String,Set<String>> reverse=new LinkedHashMap<>();
        boolean global=changes.stream().anyMatch(k->k.startsWith("DOCUMENT:"));
        Set<String> roots=new LinkedHashSet<>(changes);
        for(JsonNode node:doc.path("nodes")){
            String id=node.path("id").asText();
            if(!scope.contains(id))continue;
            if(global||node.has("file")&&changes.contains("FILE:"+node.path("file").asText()))roots.add(id);
            for(JsonNode link:node.path("links"))
                reverse.computeIfAbsent(link.asText(),k->new LinkedHashSet<>()).add(id);
        }
        return traverse(reverse,roots);
    }

    /** A targeted model task needs both prerequisites and local dependents, including cycles. */
    static Set<String> neighborhood(Map<String,? extends JsonNode> nodes,Set<String> roots){
        var edges=new HashMap<String,Set<String>>();
        for(var e:nodes.entrySet())for(var link:e.getValue().path("links")){
            String next=link.asText();
            if(!nodes.containsKey(next))continue;
            edges.computeIfAbsent(e.getKey(),k->new HashSet<>()).add(next);
            edges.computeIfAbsent(next,k->new HashSet<>()).add(e.getKey());
        }
        return traverse(edges,roots);
    }
}
