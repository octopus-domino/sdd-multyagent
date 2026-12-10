package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Human-authored fields and nodes are immutable for models, until a human edits them again. */
final class HumanRequirements {
    private HumanRequirements() {}
    static ObjectNode locked(Workflow.Run run,ArtifactValidation validation,ObjectMapper mapper) throws IOException {
        ObjectNode out=mapper.createObjectNode();
        Map<String,JsonNode> nodes=new LinkedHashMap<>();
        for(var draft:run.history()) {
            if(!"requirements".equals(draft.stepId())||draft.editedBy()==null
                ||draft.validation()==null||!"PASS".equals(draft.validation().status()))continue;
            var prior=run.history().stream().filter(d->"requirements".equals(d.stepId())
                &&java.util.Objects.equals(draft.editedFromAttempt(),d.attempt())).findFirst()
                .orElseThrow(()->new IOException("Missing original human edit"));
            var old=validation.parse(prior.content());var edited=validation.parse(draft.content());
            for(String field:java.util.List.of("title","summary"))
                if(!old.path(field).equals(edited.path(field)))out.set(field,edited.path(field));
            Map<String,JsonNode> before=new LinkedHashMap<>();
            for(JsonNode node:old.path("nodes"))before.put(node.path("id").asText(),node);
            for(JsonNode node:edited.path("nodes")) {
                String id=node.path("id").asText();
                if(!node.equals(before.get(id))||nodes.containsKey(id))nodes.put(id,node);
            }
        }
        var array=out.putArray("nodes");nodes.values().forEach(array::add);
        return out;
    }
    static boolean preserved(Workflow.Run run,ObjectNode candidate,ArtifactValidation validation) throws IOException {
        var locked=locked(run,validation,new ObjectMapper());
        for(String field:java.util.List.of("title","summary"))
            if(locked.has(field)&&!locked.path(field).equals(candidate.path(field)))return false;
        Map<String,JsonNode> actual=new LinkedHashMap<>();
        for(JsonNode node:candidate.path("nodes"))actual.put(node.path("id").asText(),node);
        for(JsonNode node:locked.path("nodes"))
            if(!node.equals(actual.get(node.path("id").asText())))return false;
        return true;
    }
}
