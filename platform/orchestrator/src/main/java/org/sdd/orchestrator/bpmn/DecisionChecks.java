package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Bounded, read-only supplementary evidence. A structural count is never an approval. */
final class DecisionChecks {
    private DecisionChecks(){}
    record Observation(String check,String measure,int count,List<String> examples,String artifactSha256){}
    static Observation run(EngineeringDecisions.Choice decision,JsonNode doc,JsonNode before,JsonNode deps){
        String check=decision.rule().check();
        var gaps=new TreeSet<String>();
        String measure;
        switch(check){
            case "TRACE"->{
                var next=new HashMap<String,Set<String>>();
                var reachable=new HashSet<String>();
                var stack=new ArrayDeque<String>();
                for(var group:List.of(deps,List.of(doc)))for(var d:group)for(var n:d.path("nodes")){
                    String id=n.path("id").asText();
                    if("REQUIREMENT".equals(n.path("kind").asText())&&reachable.add(id))stack.add(id);
                    for(var ref:n.path("links"))next.computeIfAbsent(ref.asText(),k->new HashSet<>()).add(id);
                }
                while(!stack.isEmpty())for(String id:next.getOrDefault(stack.remove(),Set.of()))if(reachable.add(id))stack.add(id);
                for(var n:doc.path("nodes"))if(!reachable.contains(n.path("id").asText()))gaps.add(n.path("id").asText());
                measure="NO_REQUIREMENT_PATH";
            }
            case "FAILURE"->{
                var errors=new TreeSet<String>();
                var covered=new HashSet<String>();
                for(var group:List.of(deps,List.of(doc)))for(var d:group)for(var n:d.path("nodes")){
                    String kind=n.path("kind").asText();
                    if(!Set.of("SCENARIO","CONTRACT_TEST","AUTOTEST").contains(kind))continue;
                    var facts=ModelFacts.parse(kind,n.path("statement").asText());
                    if("SCENARIO".equals(kind)&&facts!=null&&facts.path("then").asText().matches("HTTP [45][0-9]{2}(?: .*)?"))
                        errors.add(n.path("id").asText());
                    if("AUTOTEST".equals(kind))for(var link:n.path("links"))covered.add(link.asText());
                }
                gaps.addAll(errors);gaps.removeAll(covered);
                measure=errors.isEmpty()?"NO_EXPLICIT_HTTP_ERROR":"HTTP_ERROR_WITHOUT_AUTOTEST";
            }
            case "COMPATIBILITY"->{
                if(!before.has("nodes"))measure="NO_BASELINE";
                else{
                    var current=new HashMap<String,JsonNode>();
                    for(var n:doc.path("nodes"))current.put(n.path("id").asText(),n);
                    for(var n:before.path("nodes")){
                        String id=n.path("id").asText();
                        var now=current.get(id);
                        if(now==null||!n.path("kind").equals(now.path("kind"))||!n.path("operationId").equals(now.path("operationId"))
                                ||!n.path("links").equals(now.path("links"))||!n.path("statement").equals(now.path("statement")))gaps.add(id);
                    }
                    before.path("files").fieldNames().forEachRemaining(f->{if(!doc.path("files").path(f).equals(before.path("files").path(f)))gaps.add(f);});
                    measure="CHANGED_OR_REMOVED";
                }
            }
            default->throw new IllegalArgumentException("Unregistered extra control");
        }
        return new Observation(check,measure,gaps.size(),gaps.stream().limit(12).toList(),Workflow.hash(doc.toString()));
    }
}
