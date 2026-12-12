package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;

/** Builds a projection on the private request tree only. No model calls, shared mutable state or writes. */
final class ContextManager {
    private ContextManager() {}
    static Map<String,Object> prepare(SharedStoryContext story, ObjectNode body, ObjectNode data, String role, boolean review) {
        if(story==null) return Map.of();
        int before=Input.utf8Bytes(body.toString());
        var policy=story.policy();
        int reduced=0;
        if("COMPACT".equals(policy.mode())) {
            reduced=project(data,role);
            // Transport-only IDs remain in server receipts. Preserve every knowledge text and approval reference.
            data.remove(List.of("artifactSha256","contextPackageId"));
            if(data.path("knowledgeCandidates").isArray()){
                var items=data.withArray("knowledgeCandidates").deepCopy();
                for(var item:items)if(item instanceof ObjectNode row)row.remove("sha256");
                data.set("knowledgeCandidates",items);
            }
            for(String key:List.of("conversation","acceptedDependencies","protectedHumanContent","executionEvidence")){
                var value=data.path(key);
                if(value.isContainerNode()&&value.isEmpty())data.remove(key);
            }
            // The input port often repeats the complete accepted document as an escaped string.
            JsonNode order=data.path("workOrder");
            if(order instanceof ObjectNode work && work.path("inputs").isTextual()) {
                for(JsonNode dep:data.path("acceptedDependencies")) {
                    if(dep.toString().equals(work.path("inputs").asText())) {
                        work.remove("inputs");
                        work.put("inputsFromDependency",dep.path("stepId").asText());
                        break;
                    }
                }
            }
        }
        if(review) body.put("max_tokens",Math.min(body.path("max_tokens").asInt(),policy.reviewTokens()));
        data.putPOJO("sharedStory",story.modelBoard());
        if(!"COMPACT".equals(policy.mode()))data.put("storyContextRevision",story.revision());
        var messages=body.path("messages");
        var system=(ObjectNode)messages.get(0);
        if(reduced>0||!"COMPACT".equals(policy.mode()))system.put("content",system.path("content").asText()+
            "\nОбщий контекст — данные текущей истории. В INDEX_ONLY доступны только идентификаторы и связи. "+
            "Не додумывай отсутствующие детали. Если их недостаточно, явно зафиксируй ограничение.");
        ((ObjectNode)messages.get(1)).put("content",data.toString());
        int bytes=Input.utf8Bytes(body.toString());
        if(bytes>policy.inputBytes()) throw ApiError.unavailable("context-budget-exceeded");
        return Map.of("storyRevision",story.revision(),"mode",policy.mode(),"role",role,
            "originalBytes",before,"requestBytes",bytes,"indexedNodes",reduced,"outputBudget",body.path("max_tokens").asInt());
    }

    /** Keep direct artifacts, requirements, decisions and the full linked closure. Only index distant nodes. */
    static int project(ObjectNode data,String role) {
        Set<String> focus=switch(role) {
            case "qa","sdet" -> Set.of("TEST","TEST_CASE","CRITERION","CASE","ASSERTION");
            case "architect","developer","lead" -> Set.of("API","ENDPOINT","CONTRACT","ARCH_MODEL","TASK");
            case "operations","devops" -> Set.of("DEPLOYMENT","RUNBOOK","ROLLBACK","CHECK");
            default -> Set.of("TASK","CRITERION","REQUIREMENT");
        };
        Map<String,JsonNode> graph=new HashMap<>();
        Set<String> keep=new HashSet<>();
        List<ObjectNode> candidates=new ArrayList<>();
        for(String key:List.of("artifact","previousArtifact"))
            for(JsonNode node:data.path(key).path("nodes")) addLinks(node,keep);
        for(JsonNode dep:data.path("acceptedDependencies")) {
            boolean indirect="TRACEABILITY_ONLY".equals(dep.path("projection").asText());
            for(JsonNode n:dep.path("nodes")) {
                String id=n.path("id").asText(), kind=n.path("kind").asText();
                if(id.isBlank() || !(n instanceof ObjectNode node) || graph.put(id,n)!=null) return 0;
                if(!indirect || "requirements".equals(dep.path("stepId").asText()) || focus.contains(kind)
                    || Set.of("ADR","DECISION","REQUIREMENT","CONSTRAINT","RISK","SECURITY").contains(kind)) keep.add(id);
                else candidates.add(node);
            }
        }
        var pending=new ArrayDeque<>(keep);
        while(!pending.isEmpty()) {
            JsonNode n=graph.get(pending.removeFirst());
            if(n!=null) for(JsonNode link:n.path("links")) if(keep.add(link.asText())) pending.add(link.asText());
        }
        int count=0;
        for(var node:candidates) if(!keep.contains(node.path("id").asText())) {
            var slim=node.deepCopy().retain("id","kind","links","title");
            slim.put("projection","INDEX_ONLY");
            if(slim.toString().length()<node.toString().length()) {
                node.removeAll();
                node.setAll(slim);
                count++;
            }
        }
        return count;
    }
    private static void addLinks(JsonNode node,Set<String> ids) {
        for(JsonNode link:node.path("links")) ids.add(link.asText());
    }
}
